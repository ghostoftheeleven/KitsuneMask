use super::db::RootSettings;
use crate::daemon::{AID_APP_END, AID_APP_START, AID_ROOT, MagiskD, to_app_id, to_user_id};
use crate::db::{DbSettings, MultiuserMode};
use crate::ffi::{SuPolicy, SuRequest, exec_root_shell};
use crate::socket::IpcRead;
use base::{LoggedResult, ResultExt, WriteExt, debug, error, exit_on_error, libc, warn};
use std::os::fd::IntoRawFd;
use std::os::unix::net::{UCred, UnixStream};

#[allow(unused_imports)]
use std::os::fd::AsRawFd;

impl Default for SuRequest {
    fn default() -> Self {
        SuRequest {
            target_uid: AID_ROOT,
            target_pid: -1,
            keep_env: false,
            drop_cap: false,
            command: vec![],
            context: "".to_string(),
            gids: vec![],
        }
    }
}

#[derive(Default)]
pub struct SuInfo {
    pub(super) uid: i32,
    pub(super) eval_uid: i32,
    pub(super) settings: RootSettings,
    pub(super) review_denial: bool,
    cfg: DbSettings,
}

impl SuInfo {
    fn allow(uid: i32) -> SuInfo {
        let settings = RootSettings {
            policy: SuPolicy::Allow,
            ..Default::default()
        };
        SuInfo {
            uid,
            eval_uid: uid,
            settings,
            ..Default::default()
        }
    }

    fn deny(uid: i32) -> SuInfo {
        SuInfo {
            uid,
            eval_uid: uid,
            ..Default::default()
        }
    }
}

impl MagiskD {
    pub fn su_daemon_handler(&self, mut client: UnixStream, cred: UCred) {
        debug!(
            "su: request from uid=[{}], pid=[{}], client=[{}]",
            cred.uid,
            cred.pid.unwrap_or(-1),
            client.as_raw_fd()
        );

        let mut req = match client.read_decodable::<SuRequest>().log() {
            Ok(req) => req,
            Err(_) => {
                warn!("su: remote process probably died, abort");
                client.write_pod(&SuPolicy::Deny.repr).ok();
                return;
            }
        };

        let info = self.get_su_info(cred.uid as i32);

        // Talk to su manager
        self.notify_app(&cred, &info, &req);

        match info.settings.policy {
            SuPolicy::Restrict => req.drop_cap = true,
            SuPolicy::Allow => {}
            _ => {
                warn!("su: request rejected ({})", info.uid);
                client.write_pod(&SuPolicy::Deny.repr).ok();
                return;
            }
        }

        // At this point, the root access is granted.
        // Fork a child root process and monitor its exit value.
        let child = unsafe { libc::fork() };
        if child == 0 {
            debug!("su: fork handler");

            // Abort upon any error occurred
            exit_on_error(true);

            // ack
            client.write_pod(&0).ok();

            exec_root_shell(
                client.into_raw_fd(),
                cred.pid.unwrap_or(-1),
                &mut req,
                info.cfg.mnt_ns,
            );
            return;
        }
        if child < 0 {
            error!("su: fork failed, abort");
            return;
        }

        // Wait result
        debug!("su: waiting child pid=[{}]", child);
        let mut status = 0;
        let code = unsafe {
            if libc::waitpid(child, &mut status, 0) > 0 {
                libc::WEXITSTATUS(status)
            } else {
                -1
            }
        };
        debug!("su: return code=[{}]", code);
        client.write_pod(&code).ok();
    }

    fn get_su_info(&self, uid: i32) -> SuInfo {
        if uid == AID_ROOT {
            return SuInfo::allow(AID_ROOT);
        }

        // Every new request must observe expiry and revocation. A sliding cache
        // can otherwise extend a short-lived decision as long as requests arrive.
        self.build_su_info(uid)
    }

    #[cfg(feature = "su-check-db")]
    fn build_su_info(&self, uid: i32) -> SuInfo {
        let result = || -> LoggedResult<SuInfo> {
            let cfg = self.get_db_settings()?;

            // Check multiuser settings
            let mut eval_uid = match cfg.multiuser_mode {
                MultiuserMode::OwnerOnly => {
                    if to_user_id(uid) != 0 {
                        return Ok(SuInfo::deny(uid));
                    }
                    uid
                }
                MultiuserMode::OwnerManaged => to_app_id(uid),
                _ => uid,
            };
            if to_app_id(eval_uid) < AID_APP_START {
                eval_uid = to_app_id(eval_uid);
            }

            let mut settings = RootSettings::default();
            self.get_root_settings(eval_uid, &mut settings)?;

            let mut mgr_uid = self.get_manager_uid(to_user_id(eval_uid));
            if mgr_uid < 0 && to_app_id(eval_uid) < AID_APP_START {
                for user in self.get_users() {
                    mgr_uid = self.get_manager_uid(user);
                    if mgr_uid >= 0 {
                        break;
                    }
                }
            }

            if mgr_uid < 0 {
                settings.log = false;
                settings.notify = false;
            } else if to_app_id(uid) == to_app_id(mgr_uid) {
                // If it's the manager, allow it silently
                return Ok(SuInfo::allow(uid));
            }

            // Only signal a default denial for an owner app. Never forward a
            // work profile, headless user, explicit rule or unverified caller.
            let review_denial = cfg.kitsune_review
                && !self.is_headless
                && mgr_uid >= 0
                && (AID_APP_START..=AID_APP_END).contains(&uid)
                && uid == eval_uid
                && !settings.has_rule
                && settings.policy == SuPolicy::Deny;
            Ok(SuInfo {
                uid,
                eval_uid,
                settings,
                review_denial,
                cfg,
            })
        }();

        result.unwrap_or_else(|_| SuInfo::deny(uid))
    }

    #[cfg(not(feature = "su-check-db"))]
    fn build_su_info(&self, uid: i32) -> SuInfo {
        SuInfo::allow(uid)
    }
}
