package com.topjohnwu.magisk.ui.superuser

import com.topjohnwu.magisk.core.model.su.PackageRevision
import com.topjohnwu.magisk.core.model.su.SuPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageRevisionTest {
    private val first = PackageRevision("app.one", 100, 200)
    private val second = PackageRevision("app.two", 105, 300)

    @Test
    fun changesToAnyMemberOfSharedUidAreVisible() {
        val saved = PackageRevision.snapshot(listOf(first, second))
        assertEquals(saved, PackageRevision.snapshot(listOf(second, first)))
        assertNotEquals(saved, PackageRevision.snapshot(listOf(first.copy(updated = 500), second)))
        assertNotEquals(saved, PackageRevision.snapshot(listOf(first, second.copy(installed = 195))))
        assertNotEquals(saved, PackageRevision.snapshot(listOf(first)))
    }

    @Test
    fun onlyConsidersExistingGrantsOfOwnerApps() {
        for (uid in listOf(0, 1000, 2000, 9999, 20000, 110123)) {
            assertFalse(PackageRevision.trackable(uid, SuPolicy.ALLOW))
        }
        assertFalse(PackageRevision.trackable(10123, SuPolicy.DENY))
        assertFalse(PackageRevision.trackable(10123, SuPolicy.QUERY))
        assertTrue(PackageRevision.trackable(10000, SuPolicy.RESTRICT))
        assertTrue(PackageRevision.trackable(19999, SuPolicy.ALLOW))
    }

    @Test(expected = IllegalArgumentException::class)
    fun noSnapshotForEmptyUid() {
        PackageRevision.snapshot(emptyList())
    }
}
