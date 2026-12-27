package dev.kitsunemask.bridge.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicePolicyTest {
    private val managerApk = "/data/app/~~Abc==/dev.kitsunemask.manager-xyz==/base.apk"

    @Test fun modeUidAndArgumentMappingAreStrict() {
        assertEquals(ServiceMode.ADB, ServiceMode.fromUid(2000))
        assertEquals(ServiceMode.ROOT, ServiceMode.fromUid(0))
        assertNull(ServiceMode.fromUid(1000))
        assertNull(ServiceMode.fromUid(10123))
        assertEquals(ServiceMode.ADB, ServicePolicy.parseServerArgs(arrayOf("--mode=adb")))
        assertEquals(ServiceMode.ROOT, ServicePolicy.parseServerArgs(arrayOf("--mode=root")))
        assertNull(ServicePolicy.parseServerArgs(arrayOf("--mode=ADB")))
        assertNull(ServicePolicy.parseServerArgs(arrayOf("--mode=shell")))
        assertNull(ServicePolicy.parseServerArgs(emptyArray()))
        assertNull(ServicePolicy.parseServerArgs(arrayOf("--mode=adb", "--extra")))
    }

    @Test fun serverStartCommandIsDetachedAndRejectsUnsafePaths() {
        assertEquals(
            "(CLASSPATH='$managerApk' /system/bin/app_process /system/bin " +
                "--nice-name=kitsune_service dev.kitsunemask.bridge.service.ServiceMain --mode=adb " +
                "</dev/null >/dev/null 2>&1 &)",
            ServicePolicy.serverStartCommand(managerApk, ServiceMode.ADB),
        )
        assertTrue(ServicePolicy.serverStartCommand(managerApk, ServiceMode.ROOT).contains("--mode=root"))
        for (bad in listOf(
            "/data/local/tmp/base.apk",
            "/sdcard/base.apk",
            "/data/app/../../x/base.apk",
            "/data/app//dev.kitsunemask.manager-x/base.apk",
            "/data/app/dev.kitsunemask.manager-x/base.apk ",
            "/data/app/dev.kitsunemask.manager-x/base.apk\n",
            "/data/app/a'b/base.apk",
            "/data/app/dev.kitsunemask.manager-x/other.apk",
        )) {
            assertFalse(bad, ServicePolicy.validApkPath(bad))
            try {
                ServicePolicy.serverStartCommand(bad, ServiceMode.ADB)
                throw AssertionError("Expected rejection for $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun shQuoteEscapesSingleQuoteAndBlocksControlCharacters() {
        assertEquals("'plain'", ServicePolicy.shQuote("plain"))
        assertEquals("'a'\\''b'", ServicePolicy.shQuote("a'b"))
        for (bad in listOf("a\nb", "a\rb", "a\tb", "a\u0000b", "a\u007fb")) {
            try {
                ServicePolicy.shQuote(bad)
                throw AssertionError("Expected rejection for control char")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun userServiceCommandAndArgsRoundTrip() {
        val spec = UserServiceSpec("123e4567-e89b-42d3-a456-426614174000", "com.example.app", "com.example.app.\$InnerService", 0)
        val nice = ServicePolicy.userServiceProcessName(spec.pkg, "shell")
        assertEquals("com.example.app:shell", nice)
        val cmd = ServicePolicy.userServiceCommand(managerApk, "/system/bin/app_process", nice, spec)
        assertTrue(cmd.startsWith("(CLASSPATH='$managerApk' /system/bin/app_process /system/bin --nice-name='"))
        assertTrue(cmd.endsWith("</dev/null >/dev/null 2>&1 &)"))

        val argv = arrayOf("--token=${spec.token}", "--package=${spec.pkg}", "--class=${spec.className}", "--user=0")
        assertEquals(spec, ServicePolicy.parseUserServiceArgs(argv))
        assertEquals(
            spec,
            ServicePolicy.parseUserServiceArgs(arrayOf("--user=0", "--class=${spec.className}", "--token=${spec.token}", "--package=${spec.pkg}")),
        )
        assertNull(ServicePolicy.parseUserServiceArgs(argv + "--user=1"))
        assertNull(ServicePolicy.parseUserServiceArgs(argv.dropLast(1).toTypedArray()))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=${spec.token}", "--token=${spec.token}", "--class=x.Y", "--user=0")))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=${spec.token}", "--package=${spec.pkg}", "--class=${spec.className}", "--user=-1")))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=${spec.token}", "--package=${spec.pkg}", "--class=${spec.className}", "--user=64")))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=${spec.token}", "--package=${spec.pkg}", "--class=${spec.className}", "--user=abc")))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=bad token", "--package=${spec.pkg}", "--class=${spec.className}", "--user=0")))
        assertNull(ServicePolicy.parseUserServiceArgs(arrayOf("--token=${spec.token}", "--package=${spec.pkg}", "--class=Bad;id", "--user=0")))

        try {
            ServicePolicy.userServiceCommand(managerApk, "/data/local/tmp/app_process", nice, spec)
            throw AssertionError("Expected rejection for custom app_process path")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun processNameSanitizationNeverAllowsShellBreakout() {
        val name = ServicePolicy.userServiceProcessName("com.example.app", "evil;shell' \$(id)")
        assertTrue(name.matches(Regex("[A-Za-z0-9_.:]{1,120}")))
        assertFalse(name.contains(";"))
        assertEquals("com.example.app:user_service", ServicePolicy.userServiceProcessName("com.example.app", null))
        assertTrue(ServicePolicy.userServiceProcessName("com.example.app", "x".repeat(300)).length <= 120)
    }

    @Test fun packageClassAndTokenValidators() {
        assertTrue(ServicePolicy.validPackageName("com.example.app2"))
        assertFalse(ServicePolicy.validPackageName("a"))
        assertFalse(ServicePolicy.validPackageName("com..app"))
        assertFalse(ServicePolicy.validPackageName("com.example.\napp"))
        assertTrue(ServicePolicy.validClassName("a.b.C\$Inner"))
        assertFalse(ServicePolicy.validClassName("a..C"))
        assertFalse(ServicePolicy.validClassName("a b.C"))
        assertTrue(ServicePolicy.validToken("123e4567-e89b-42d3-a456-426614174000"))
        assertFalse(ServicePolicy.validToken("short"))
    }

    @Test fun grantExpiryAndDeadlineBoundary() {
        val book = GrantBook()
        book.allow(10123, "com.example.app", "Example", now = 1000L, durationMs = 300_000L, installTime = 10L)
        assertTrue(book.isAllowed(10123, "com.example.app", now = 1000L, installTime = 10L))
        assertTrue(book.isAllowed(10123, "com.example.app", now = 300_999L, installTime = 10L))
        assertFalse(book.isAllowed(10123, "com.example.app", now = 301_000L, installTime = 10L))
        assertEquals(listOf(10123), book.expire(301_000L))
        assertNull(book.get(10123, 301_001L))
        assertTrue(book.expire(301_001L).isEmpty())
    }

    @Test fun unlimitedGrantLastsUntilRevokeAndNotAcrossInstallChange() {
        val book = GrantBook()
        book.allow(10123, "com.example.app", "Example", now = 1000L, durationMs = 0L, installTime = 10L)
        assertTrue(book.isAllowed(10123, "com.example.app", now = 999_999_999L, installTime = 10L))
        assertTrue(book.expire(999_999_999L).isEmpty())
        // Reinstall changes firstInstallTime.
        assertFalse(book.isAllowed(10123, "com.example.app", now = 2000L, installTime = 11L))
        assertFalse(book.isAllowed(10123, "com.other.app", now = 2000L, installTime = 10L))
        assertTrue(book.revoke(10123))
        assertFalse(book.revoke(10123))
        assertFalse(book.isAllowed(10123, "com.example.app", now = 2000L, installTime = 10L))
    }

    @Test fun invalidDurationsAndNonAppUidsAreRejected() {
        val book = GrantBook()
        for (duration in listOf(-1L, 1L, 60_000L, Long.MAX_VALUE)) {
            try {
                book.allow(10123, "com.example.app", "App", 0L, duration, 1L)
                throw AssertionError("Expected invalid duration $duration")
            } catch (_: IllegalArgumentException) {
            }
        }
        for (uid in listOf(0, 1000, 2000, 9999, 100000, 10123 + 100000)) {
            try {
                book.allow(uid, "com.example.app", "App", 0L, 300_000L, 1L)
                throw AssertionError("Expected invalid uid $uid")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun deniedEntriesStayUntilChangedAndAreReported() {
        val book = GrantBook()
        book.deny(10124, "com.other.app", "Other", 100L, 5L)
        assertFalse(book.isAllowed(10124, "com.other.app", 100L, 5L))
        assertTrue(book.get(10124, 50_000L)?.denied == true)
        assertTrue(book.expire(10_000_000L).isEmpty())
        val view = book.snapshot(200L) { 3 }.single()
        assertTrue(view.denied)
        assertEquals(3, view.attachedCount)
    }

    @Test fun promptCoalescingDoesNotExtendDeadlineAndCapsCount() {
        val book = PromptBook()
        val first = book.add(10100, "com.a.app", "A", pid = 100, requestCode = 1, now = 0L)
        val second = book.add(10100, "com.a.app", "A", pid = 100, requestCode = 2, now = 50_000L)
        assertEquals(first, second)
        val view = book.snapshot(59_000L).single()
        assertEquals(60_000L, view.deadline)
        // Just before expiry it is still live with both requesters.
        val taken = book.take(first, now = 59_999L)
        assertNotNull(taken)
        assertEquals(setOf(PromptBook.Requester(100, 1), PromptBook.Requester(100, 2)), taken!!.requesters.toSet())
        assertNull(book.take(first, now = 60_000L))

        // Capacity cap returns -1 so callers can deny immediately.
        val cap = PromptBook()
        for (i in 0 until ServicePolicy.MAX_PROMPTS) {
            val id = cap.add(11000 + i, "com.cap.app$i", "App", pid = 200 + i, requestCode = 1, now = 0L)
            assertTrue(id > 0)
        }
        assertEquals(-1, cap.add(12000, "com.extra.app", "Extra", pid = 900, requestCode = 1, now = 1L))
    }

    @Test fun promptExpiryAndCancellationReturnRequesters() {
        val book = PromptBook()
        book.add(10101, "com.one.app", "One", pid = 11, requestCode = 7, now = 100L)
        book.add(10102, "com.two.app", "Two", pid = 22, requestCode = 8, now = 100L)

        val cancelled = book.cancelForUid(10101)
        assertNotNull(cancelled)
        assertEquals(10101, cancelled!!.uid)
        assertNull(book.cancelForUid(10101))

        val expired = book.expire(100L + ServicePolicy.PROMPT_TIMEOUT_MS)
        assertEquals(1, expired.size)
        assertEquals(10102, expired[0].uid)
        assertEquals(listOf(PromptBook.Requester(22, 8)), expired[0].requesters.toList())
        assertTrue(book.snapshot(70_000L).isEmpty())
    }
}
