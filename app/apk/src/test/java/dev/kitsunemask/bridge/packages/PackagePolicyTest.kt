package dev.kitsunemask.bridge.packages

import org.junit.Assert.*
import org.junit.Test

class PackagePolicyTest {
    private val app = PackageClient(PackagePolicy.CANTA, "Canta", 10144, 5, 6,
        PackagePolicy.clients.getValue(PackagePolicy.CANTA))

    @Test fun onlyOneVerifiedOwner() {
        val owners = listOf(app.name)
        assertTrue(PackagePolicy.matches(app, owners))
        assertFalse(PackagePolicy.matches(app.copy(uid = 110144), owners))
        assertFalse(PackagePolicy.matches(app.copy(signer = "fake"), owners))
        assertFalse(PackagePolicy.matches(app, owners + "another.package"))
        assertFalse(PackagePolicy.matches(app, emptyList()))
        assertFalse(PackagePolicy.matches(app.copy(name = "com.unknown"), listOf("com.unknown")))
    }

    @Test fun shellCannotConsumeRootOrViceVersa() {
        for (mode in AccessMode.entries) {
            val decision = Approval(app, mode, 120)
            val other = if (mode == AccessMode.ADB) 0 else 2000
            assertFalse(decision.authorized(mode.uid, app, 121))
            assertFalse(decision.claim(other, app, 121))
            assertFalse(decision.claim(app.uid, app, 121))
            assertFalse(decision.claim(mode.uid, app.copy(updated = 7), 121))
            assertTrue(decision.claim(mode.uid, app, 122))
            assertFalse(decision.claim(mode.uid, app, 123))
            assertTrue(decision.authorized(mode.uid, app, 123))
            assertFalse(decision.authorized(mode.uid, null, 123))
            assertFalse(decision.authorized(other, app, 123))
            assertFalse(decision.authorized(mode.uid, app.copy(installed = 9), 123))
            assertFalse(decision.authorized(mode.uid, app.copy(uid = 10500), 123))
            decision.revoke()
            assertFalse(decision.authorized(mode.uid, app, 124))
        }
    }

    @Test fun oneMinuteToConnectFiveMinutesTotal() {
        val pending = Approval(app, AccessMode.ADB, 1000)
        assertFalse(pending.claim(2000, app, 999))
        assertFalse(pending.claim(2000, app, 61000))
        val session = Approval(app, AccessMode.ADB, 1000)
        assertTrue(session.claim(2000, app, 60999))
        assertTrue(session.authorized(2000, app, 300999))
        assertFalse(session.authorized(2000, app, 301000))
    }

    @Test fun ordinaryPackageOperationsOnly() {
        assertTrue(PackagePolicy.installOptions(intArrayOf(2), "", 0))
        assertTrue(PackagePolicy.installOptions(intArrayOf(), null, Int.MIN_VALUE))
        assertFalse(PackagePolicy.installOptions(intArrayOf(2, 4), null, 0))
        assertFalse(PackagePolicy.installOptions(intArrayOf(), "another.app", 0))
        assertFalse(PackagePolicy.installOptions(intArrayOf(), null, 10))
        for (name in listOf(PackagePolicy.MANAGER, PackagePolicy.IWO, app.name, "x", "com.\nother")) {
            assertFalse(PackagePolicy.userPackage(name, 10400, false))
        }
        assertFalse(PackagePolicy.userPackage("com.example.app", 10123, true))
        assertFalse(PackagePolicy.userPackage("com.example.app", 1000, false))
        assertTrue(PackagePolicy.userPackage("com.example.app", 10123, false))
    }
}
