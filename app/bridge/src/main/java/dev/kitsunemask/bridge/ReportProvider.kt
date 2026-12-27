package dev.kitsunemask.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** ADB can only submit a report to the active screen. No database or command interface. */
internal object Incoming {
    private val window = ReceiptWindow()
    val result = MutableStateFlow<Report?>(null)
    @Synchronized fun open() {
        result.value = null
        window.open(SystemClock.elapsedRealtime())
    }
    @Synchronized fun close() {
        window.close()
        result.value = null
    }
    @Synchronized fun deliver(uid: Int, report: Report): Boolean {
        if (!window.consume(SystemClock.elapsedRealtime(), uid)) return false
        result.value = report
        return true
    }
}

class ReportProvider : ContentProvider() {
    override fun onCreate() = true

    private fun receive(uid: Int, arg: String): Boolean {
        if (uid != 2000 || arg.length !in 1..1600 || !arg.matches(Regex("[A-Za-z0-9_-]+"))) return false
        return try {
            val data = JSONObject(String(Base64.decode(arg, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8))
            if (data.optString("scope") != "read-only" ||
                data.optString("firmware_compatibility") != "not_assessed" ||
                data.optInt("api") != Build.VERSION.SDK_INT) return false
            val report = Report.from(data.keys().asSequence().associateWith { data.optString(it) })
            Incoming.deliver(uid, report)
        } catch (_: Exception) {
            false
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply {
        putBoolean("accepted", method == "report" && arg != null && receive(Binder.getCallingUid(), arg))
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
