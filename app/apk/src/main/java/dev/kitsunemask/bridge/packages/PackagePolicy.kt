package dev.kitsunemask.bridge.packages

enum class AccessMode(val uid: Int) { ADB(2000), ROOT(0) }
enum class Stage { IDLE, WAITING, ACTIVE, ERROR }

data class PackageClient(
    val name: String,
    val label: String,
    val uid: Int,
    val installed: Long,
    val updated: Long,
    val signer: String,
)

data class AccessState(
    val stage: Stage = Stage.IDLE,
    val mode: AccessMode? = null,
    val client: PackageClient? = null,
    val expiresAt: Long = 0L,
)

internal object PackagePolicy {
    const val MANAGER = "dev.kitsunemask.manager"
    const val CANTA = "io.github.samolego.canta"
    const val IWO = "dev.zwander.installwithoptions"
    const val WAIT = 60_000L
    const val DURATION = 300_000L
    const val REPLACE_EXISTING = 0x00000002
    const val MAX_BYTES = 512L * 1024L * 1024L
    val clients = mapOf(
        CANTA to "0a2640317c43272188c3e13194c15460691f12c39ea19bba727dd67fb56289d4",
        IWO to "e6565e92740a44d5550a03dc34f1b2a736f8b13f60a2a5f29f1fb9364b6fc56e",
    )

    fun matches(c: PackageClient, packages: List<String>) =
        c.uid in 10000..19999 && packages.singleOrNull() == c.name &&
            clients[c.name] == c.signer && c.installed > 0L && c.updated > 0L

    fun userPackage(name: String, uid: Int, system: Boolean) =
        !system && uid in 10000..19999 && name != MANAGER && name !in clients &&
            name.length in 3..255 && name.matches(Regex("[a-zA-Z]\\w*(?:\\.[a-zA-Z]\\w*)+"))

    fun installOptions(options: IntArray, installer: String?, user: Int): Boolean =
        options.all { it == REPLACE_EXISTING } && installer.isNullOrBlank() && (user == 0 || user == Int.MIN_VALUE)
}

/** A decision is for one installation, one mode and one connection. No grants on disk. */
internal class Approval(val app: PackageClient, val mode: AccessMode, val since: Long) {
    var linked = false
        private set
    var revoked = false
        private set
    val deadline get() = since + if (linked) PackagePolicy.DURATION else PackagePolicy.WAIT

    fun live(now: Long) = !revoked && now >= since && now < deadline

    fun claim(uid: Int, actual: PackageClient?, now: Long): Boolean {
        if (linked || uid != mode.uid || !live(now) || actual != app) return false
        linked = true
        return true
    }

    fun authorized(uid: Int, actual: PackageClient?, now: Long) =
        linked && live(now) && uid == mode.uid && actual == app

    fun revoke() { revoked = true }
}
