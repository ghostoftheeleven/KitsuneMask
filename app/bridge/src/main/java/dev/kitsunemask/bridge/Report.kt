package dev.kitsunemask.bridge

/** Only these values may be displayed or shared. No identifiers or unconstrained adb output. */
internal data class Report(
    val locked: Boolean?,
    val verified: String?,
    val filesystem: String?,
    val ab: Boolean?,
    val virtualAb: Boolean?,
    val dynamic: Boolean?,
    val slot: String?,
) {
    companion object {
        private fun String?.flag() = when (this) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
        private val filesystems = setOf(
            "erofs", "ext2", "ext3", "ext4", "ext2/ext3", "ext2/ext3/ext4",
            "f2fs", "overlay", "overlayfs", "ramfs", "rootfs", "squashfs", "tmpfs",
        )

        fun from(fields: Map<String, String?>): Report = Report(
            fields["flash_locked"].flag(),
            fields["verified_boot"]?.takeIf { it in setOf("green", "yellow", "orange", "red") },
            fields["system_fs"]?.lowercase()?.takeIf(filesystems::contains),
            fields["ab_updates"].flag(), fields["virtual_ab"].flag(),
            fields["dynamic_partitions"].flag(),
            fields["slot_suffix"]?.takeIf { it == "_a" || it == "_b" },
        )
    }
}

/** A single-use window measured against elapsed time. Never persisted across reboot. */
internal class ReceiptWindow {
    private var start: Long? = null
    fun open(now: Long) { start = now }
    fun close() { start = null }
    fun consume(now: Long, uid: Int): Boolean {
        val since = start ?: return false
        if (uid != 2000 || now < since || now - since >= WINDOW_MS) return false
        close()
        return true
    }
    companion object { const val WINDOW_MS = 60_000L }
}

internal fun wirelessPort(text: String): Int? =
    text.takeIf { it.length in 4..5 && it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1024..65535 }

internal fun validPairingCode(text: String) = text.length == 6 && text.all { it in '0'..'9' }

internal fun parseShellReport(text: String): Report {
    val lines = text.replace("\r\n", "\n").removeSuffix("\n").split('\n')
    val fields = listOf("flash_locked", "verified_boot", "ab_updates", "virtual_ab",
        "dynamic_partitions", "slot_suffix", "system_fs")
    require(lines.size == fields.size + 1 && lines.last() == "KITSUNE_END")
    return Report.from(fields.zip(lines).toMap())
}
