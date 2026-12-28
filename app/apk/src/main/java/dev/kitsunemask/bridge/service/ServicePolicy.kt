package dev.kitsunemask.bridge.service

/**
 * Pure policy, launch command builders and in-memory grant/prompt books for the
 * Kitsune Shizuku-compatible service. Kept free of Android imports so JVM unit
 * tests exercise every rule without a device.
 */
enum class ServiceMode(val uid: Int, val wire: String) {
    ADB(2000, "adb"),
    ROOT(0, "root"),
    ;

    companion object {
        fun fromUid(uid: Int): ServiceMode? = when (uid) {
            2000 -> ADB
            0 -> ROOT
            else -> null
        }

        fun fromArg(arg: String): ServiceMode? = when (arg) {
            "--mode=adb" -> ADB
            "--mode=root" -> ROOT
            else -> null
        }
    }
}

data class GrantView(
    val uid: Int,
    val pkg: String,
    val label: String,
    val denied: Boolean,
    val deadline: Long?,
    val attachedCount: Int,
    val lastActiveAt: Long = 0L,
)

data class PromptView(
    val id: Int,
    val uid: Int,
    val pkg: String,
    val label: String,
    val deadline: Long,
)

data class UserServiceSpec(
    val token: String,
    val pkg: String,
    val className: String,
    val userId: Int,
)

object ServicePolicy {
    const val MANAGER_PACKAGE = "dev.kitsunemask.manager"
    const val ENTRY_CLASS = "dev.kitsunemask.bridge.service.ServiceMain"
    const val USER_SERVICE_ENTRY = "dev.kitsunemask.bridge.service.UserServiceMain"
    const val BRIDGE_AUTHORITY = "$MANAGER_PACKAGE.kitsune.service"

    const val API_VERSION = 13
    const val PATCH_VERSION = 6
    const val BINDER_DESCRIPTOR = "moe.shizuku.server.IShizukuService"
    const val CONTROL_DESCRIPTOR = "dev.kitsunemask.service.CONTROL"
    const val API_PERMISSION = "moe.shizuku.manager.permission.API_V23"
    const val V3_META = "moe.shizuku.client.V3_SUPPORT"
    const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
    const val US_TOKEN_ARG = "shizuku:user-service-arg-token"

    // Internal manager-only control transactions on the service binder.
    const val TX_STATE = 41001
    const val TX_RESPOND_PROMPT = 41002
    const val TX_SET_GRANT = 41003
    const val TX_STOP = 41004
    const val TX_PUSH_BINDER = 41005

    // Grant actions for TX_SET_GRANT.
    const val GRANT_ALLOW = 1
    const val GRANT_DENY = 2
    const val GRANT_REVOKE = 3

    const val USER_SERVICE_DESTROY = 16777115
    const val PROMPT_TIMEOUT_MS = 60_000L
    const val MIN_CONFIRM_MS = 1_000L
    const val MAX_PROMPTS = 64

    // Shizuku ConfigManager flag values (FLAG_ALLOWED = 1 << 1, FLAG_DENIED = 1 << 2).
    const val FLAG_ALLOWED = 1 shl 1
    const val FLAG_DENIED = 1 shl 2
    const val MASK_PERMISSION = FLAG_ALLOWED or FLAG_DENIED

    // 0 means "until revoked or service stops". Durations are milliseconds.
    val DURATIONS = listOf(300_000L, 900_000L, 3_600_000L, 0L)
    const val DEFAULT_DURATION = 0L

    private val packageRegex = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")
    private val classRegex = Regex("[a-zA-Z_$][a-zA-Z0-9_$]*(\\.[a-zA-Z_$][a-zA-Z0-9_$]*)*")
    private val tokenRegex = Regex("[A-Za-z0-9-]{16,128}")
    private val apkPathRegex = Regex("/data/app/[A-Za-z0-9._~=-]{1,140}(/[A-Za-z0-9._~=-]{1,140})?/base[.]apk")
    private val niceNameRegex = Regex("[A-Za-z0-9_.:]{1,120}")

    fun isAppUid(uid: Int) = uid in 10000..19999

    fun validPackageName(name: String) =
        name.length in 3..255 && packageRegex.matches(name) && !name.contains("..")

    fun validClassName(name: String) =
        name.length in 1..512 && classRegex.matches(name)

    fun validToken(token: String) = tokenRegex.matches(token)

    fun validApkPath(path: String) =
        path.length <= 512 && apkPathRegex.matches(path) && !path.contains("..") && !path.contains("//")

    fun validDuration(ms: Long) = ms in DURATIONS

    fun userServiceProcessName(pkg: String, suffix: String?): String {
        val clean = suffix.orEmpty().filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_:." }
            .take(64).trim(':').ifBlank { "user_service" }
        val full = if (clean.startsWith("$pkg:")) clean else "$pkg:$clean"
        require(niceNameRegex.matches(full) && validPackageName(pkg)) { "Invalid process name" }
        return full
    }

    fun shQuote(value: String): String {
        require(value.none { it.code < 32 || it.code == 127 }) { "Control character in shell argument" }
        return "'" + value.replace("'", "'\\''") + "'"
    }

    /**
     * Detached app_process command. Server accepts only --mode=adb or --mode=root
     * and independently checks Process.myUid() matches before initializing.
     */
    fun serverStartCommand(apkPath: String, mode: ServiceMode): String {
        require(validApkPath(apkPath)) { "Unexpected manager APK path" }
        val command = "CLASSPATH=${shQuote(apkPath)} /system/bin/app_process /system/bin " +
            "--nice-name=kitsune_service $ENTRY_CLASS --mode=${mode.wire}"
        return "($command </dev/null >/dev/null 2>&1 &)"
    }

    fun parseServerArgs(args: Array<String>): ServiceMode? =
        args.singleOrNull()?.let { ServiceMode.fromArg(it) }

    fun userServiceCommand(
        managerApk: String,
        appProcess: String,
        niceName: String,
        spec: UserServiceSpec,
    ): String {
        require(validApkPath(managerApk)) { "Unexpected manager APK path" }
        require(appProcess == "/system/bin/app_process" || appProcess == "/system/bin/app_process32") {
            "Unexpected app_process path"
        }
        require(niceNameRegex.matches(niceName)) { "Invalid nice name" }
        require(validToken(spec.token) && validPackageName(spec.pkg) &&
            validClassName(spec.className) && spec.userId in 0..63) { "Invalid user service spec" }
        val command = "CLASSPATH=${shQuote(managerApk)} $appProcess /system/bin " +
            "--nice-name=${shQuote(niceName)} $USER_SERVICE_ENTRY " +
            "--token=${shQuote(spec.token)} --package=${shQuote(spec.pkg)} " +
            "--class=${shQuote(spec.className)} --user=${shQuote(spec.userId.toString())}"
        return "($command </dev/null >/dev/null 2>&1 &)"
    }

    fun parseUserServiceArgs(args: Array<String>): UserServiceSpec? {
        if (args.size != 4) return null
        val map = HashMap<String, String>(4)
        for (arg in args) {
            val eq = arg.indexOf('=')
            if (eq <= 2) return null
            val key = arg.substring(0, eq)
            val value = arg.substring(eq + 1)
            if (key !in setOf("--token", "--package", "--class", "--user") || map.put(key, value) != null)
                return null
        }
        val userId = map.getValue("--user").toIntOrNull() ?: return null
        val spec = UserServiceSpec(
            map.getValue("--token"),
            map.getValue("--package"),
            map.getValue("--class"),
            userId,
        )
        if (!validToken(spec.token) || !validPackageName(spec.pkg) ||
            !validClassName(spec.className) || spec.userId !in 0..63) return null
        return spec
    }
}

/** In-memory per-UID grants. Deadlines use SystemClock.elapsedRealtime() values. */
internal class GrantBook(private val events: PermissionEvents? = null) {
    data class Entry(
        val uid: Int,
        val pkg: String,
        val label: String,
        val denied: Boolean,
        val since: Long,
        val deadline: Long?,
        val installTime: Long,
        var lastActiveAt: Long = 0L,
    )

    private val entries = LinkedHashMap<Int, Entry>()

    private fun live(entry: Entry, now: Long): Boolean =
        now >= entry.since && (entry.deadline == null || now < entry.deadline)

    /** Read-only lookup; expiry removal and cleanup belong to expire(now). */
    fun get(uid: Int, now: Long): Entry? =
        entries[uid]?.takeIf { live(it, now) }

    fun allow(uid: Int, pkg: String, label: String, now: Long, durationMs: Long, installTime: Long) {
        require(ServicePolicy.isAppUid(uid) && ServicePolicy.validPackageName(pkg)) { "Invalid grant identity" }
        require(ServicePolicy.validDuration(durationMs)) { "Invalid grant duration" }
        val deadline = if (durationMs == 0L) null else now + durationMs
        entries[uid] = Entry(uid, pkg, label, false, now, deadline, installTime)
        events?.record(AccessAction.GRANTED, pkg, durationMs)
    }

    fun deny(uid: Int, pkg: String, label: String, now: Long, installTime: Long) {
        require(ServicePolicy.isAppUid(uid) && ServicePolicy.validPackageName(pkg)) { "Invalid grant identity" }
        entries[uid] = Entry(uid, pkg, label, true, now, null, installTime)
        events?.record(AccessAction.BLOCKED, pkg)
    }

    fun revoke(uid: Int, invalidated: Boolean = false): Boolean {
        val entry = entries.remove(uid) ?: return false
        val action = when {
            invalidated -> AccessAction.INVALIDATED
            entry.denied -> AccessAction.UNBLOCKED
            else -> AccessAction.REVOKED
        }
        events?.record(action, entry.pkg)
        return true
    }

    fun isAllowed(uid: Int, pkg: String, now: Long, installTime: Long?): Boolean {
        val entry = get(uid, now) ?: return false
        return !entry.denied && entry.pkg == pkg && entry.installTime == installTime
    }

    // An authorized API use, never a command or argument. Wall time is for
    // display only and discarded with the grant. Deadlines remain monotonic.
    fun recordUse(uid: Int, pkg: String, now: Long, installTime: Long, wallTime: Long) {
        val entry = get(uid, now) ?: return
        if (!entry.denied && entry.pkg == pkg && entry.installTime == installTime && wallTime > 0L) {
            entry.lastActiveAt = wallTime
        }
    }

    /** Removes expired time-limited grants and returns their UIDs. */
    fun expire(now: Long): List<Int> {
        val expired = entries.values.filter {
            !it.denied && it.deadline != null && now >= it.deadline
        }.map { it.uid }
        expired.forEach { uid ->
            entries.remove(uid)?.let { events?.record(AccessAction.EXPIRED, it.pkg) }
        }
        return expired
    }

    fun snapshot(now: Long, attachedCount: (Int) -> Int): List<GrantView> =
        entries.values.filter { live(it, now) }.map {
            GrantView(it.uid, it.pkg, it.label, it.denied, it.deadline, attachedCount(it.uid), it.lastActiveAt)
        }
}

/**
 * Coalesces concurrent permission requests per UID into one prompt with a fixed
 * 60-second deadline so every requesting process receives a callback.
 */
internal class PromptBook(private val events: PermissionEvents? = null) {
    data class Requester(val pid: Int, val requestCode: Int)
    data class Prompt(
        val id: Int,
        val uid: Int,
        val pkg: String,
        val label: String,
        val deadline: Long,
        val requesters: LinkedHashSet<Requester>,
    )

    private val prompts = LinkedHashMap<Int, Prompt>()
    private val byUid = HashMap<Int, Int>()
    private var nextId = 1

    fun add(uid: Int, pkg: String, label: String, pid: Int, requestCode: Int, now: Long): Int {
        require(ServicePolicy.isAppUid(uid) && ServicePolicy.validPackageName(pkg))
        byUid[uid]?.let { id ->
            val existing = prompts[id]
            if (existing != null) {
                existing.requesters.add(Requester(pid, requestCode))
                return existing.id
            }
        }
        if (prompts.size >= ServicePolicy.MAX_PROMPTS) {
            events?.record(AccessAction.NOT_GRANTED, pkg)
            return -1
        }
        val id = nextId++
        if (nextId == Int.MAX_VALUE) nextId = 1
        val prompt = Prompt(
            id, uid, pkg, label, now + ServicePolicy.PROMPT_TIMEOUT_MS,
            linkedSetOf(Requester(pid, requestCode)),
        )
        prompts[id] = prompt
        byUid[uid] = id
        events?.record(AccessAction.REQUESTED, pkg)
        return id
    }

    fun get(id: Int, now: Long): Prompt? =
        prompts[id]?.takeIf { now < it.deadline }

    /** Removes a live prompt and returns it, or null if unknown/expired. */
    fun take(id: Int, now: Long): Prompt? {
        val prompt = get(id, now) ?: return null
        removePrompt(id)
        return prompt
    }

    fun cancelForUid(uid: Int): Prompt? {
        val id = byUid[uid] ?: return null
        val prompt = prompts.remove(id)
        byUid.remove(uid)
        return prompt
    }

    fun expire(now: Long): List<Prompt> {
        val result = ArrayList<Prompt>()
        val ids = prompts.filterValues { now >= it.deadline }.keys.toList()
        for (id in ids) {
            val prompt = prompts.remove(id) ?: continue
            if (byUid[prompt.uid] == id) byUid.remove(prompt.uid)
            result.add(prompt)
            events?.record(AccessAction.TIMED_OUT, prompt.pkg)
        }
        return result
    }

    private fun removePrompt(id: Int) {
        val prompt = prompts.remove(id) ?: return
        if (byUid[prompt.uid] == id) byUid.remove(prompt.uid)
    }

    fun snapshot(now: Long): List<PromptView> =
        prompts.values.filter { now < it.deadline }
            .map { PromptView(it.id, it.uid, it.pkg, it.label, it.deadline) }
}
