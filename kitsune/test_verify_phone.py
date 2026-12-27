from unittest import TestCase

from verify_phone import ABIS, PUBLIC_LIBS, audit, audit_release_manifest


class PhoneAuditTest(TestCase):
    badging = ("package: name='dev.kitsunemask.phone' versionCode='3110002' "
               "versionName='31.1-kitsune.phone.2'\nuses-permission: name='android.permission.INTERNET'\n")
    files = [f"lib/{abi}/{name}" for abi in ABIS for name in PUBLIC_LIBS]

    def test_accepts_all_four_abis(self):
        audit(self.badging, self.files)

    def test_release_excludes_binder_test(self):
        audit_release_manifest("  E: activity (line=10)\n  E: provider (line=19)")
        for extra in ("  E: service (line=28)", "dev.kitsunemask.phone.permission.BINDER_TEST"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                audit_release_manifest("E: application\n" + extra)

    def test_rejects_manager_package(self):
        with self.assertRaises(ValueError):
            audit(self.badging.replace(".phone'", ".manager'"), self.files)

    def test_no_extra_permissions(self):
        for kind in ("uses-permission", "uses-permission-sdk-23"):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                audit(self.badging + kind + ": name='android.permission.READ_PHONE_STATE'\n", self.files)

    def test_no_installers(self):
        for extra in ("assets/boot_patch.sh", "lib/arm64-v8a/libmagisk.so",
                      "META-INF/com/google/android/update-binary", "assets/embedded.apk"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                audit(self.badging, [*self.files, extra])

    def test_no_missing_abis(self):
        with self.assertRaises(ValueError):
            audit(self.badging, self.files[1:])
