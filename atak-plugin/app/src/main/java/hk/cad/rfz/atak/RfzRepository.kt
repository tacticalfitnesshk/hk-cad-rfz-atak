package hk.cad.rfz.atak

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.atakmap.android.importexport.ImportExportMapComponent
import com.atakmap.android.ipc.AtakBroadcast
import com.atakmap.coremap.filesystem.FileSystemUtils
import com.atakmap.coremap.log.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile

data class RfzSyncState(
    val ok: Boolean,
    val message: String,
    val cadDateHkt: String,
    val rfzCount: Int,
    val azCount: Int,
    val lastSyncHkt: String,
    val kmzSha256: String
)

/**
 * Handles downloading the daily permanent KMZ + status.json from GitHub,
 * verifying SHA-256 and ZIP/KML integrity, caching atomically for offline use,
 * and broadcasting ATAK's native KML/KMZ import intent.
 */
class RfzRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getKmzUrl(): String =
        prefs.getString(KEY_KMZ_URL, BuildConfig.DEFAULT_KMZ_URL) ?: BuildConfig.DEFAULT_KMZ_URL

    fun setKmzUrl(url: String) {
        prefs.edit().putString(KEY_KMZ_URL, url.trim()).apply()
    }

    fun resetKmzUrl() {
        prefs.edit().remove(KEY_KMZ_URL).apply()
    }

    fun getStatusUrl(): String {
        val kmzUrl = getKmzUrl()
        return if (kmzUrl == BuildConfig.DEFAULT_KMZ_URL) {
            BuildConfig.DEFAULT_STATUS_URL
        } else if (kmzUrl.endsWith("/HK_RFZ_Latest.kmz")) {
            kmzUrl.removeSuffix("/HK_RFZ_Latest.kmz") + "/status.json"
        } else {
            ""
        }
    }

    fun cachedKmzFile(): File {
        val overlaysDir = FileSystemUtils.getItem("overlays")
        if (!overlaysDir.exists()) overlaysDir.mkdirs()
        return File(overlaysDir, CACHE_FILENAME)
    }

    fun hasCachedKmz(): Boolean = cachedKmzFile().let { it.exists() && it.length() > 0 }

    fun getSavedState(): RfzSyncState = RfzSyncState(
        ok = hasCachedKmz(),
        message = prefs.getString(KEY_LAST_MSG, if (hasCachedKmz()) "Cached overlay ready" else "Not synced yet") ?: "",
        cadDateHkt = prefs.getString(KEY_CAD_DATE, "--") ?: "--",
        rfzCount = prefs.getInt(KEY_RFZ_COUNT, -1),
        azCount = prefs.getInt(KEY_AZ_COUNT, -1),
        lastSyncHkt = prefs.getString(KEY_LAST_SYNC, "Never") ?: "Never",
        kmzSha256 = prefs.getString(KEY_KMZ_SHA256, "") ?: ""
    )

    fun isSyncRecommended(): Boolean {
        if (!hasCachedKmz()) return true
        val lastCadDate = prefs.getString(KEY_CAD_DATE, "") ?: ""
        val today = todayHktString()
        if (lastCadDate != today) return true
        val lastSyncMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        return (System.currentTimeMillis() - lastSyncMs) > TWELVE_HOURS_MS
    }

    fun syncNow(forceDownload: Boolean): RfzSyncState {
        return try {
            var remoteSha = ""
            var cadDate = todayHktString()
            var rfzCount = -1
            var azCount = -1

            val statusUrl = getStatusUrl()
            if (statusUrl.isNotBlank()) {
                try {
                    val statusJson = JSONObject(String(httpGetBytes(statusUrl), Charsets.UTF_8))
                    remoteSha = statusJson.optString("kmz_sha256", "")
                    cadDate = statusJson.optString("cad_date_hkt", cadDate)
                    rfzCount = statusJson.optInt("rfz_count", -1)
                    azCount = statusJson.optInt("az_count", -1)
                } catch (e: Exception) {
                    Log.w(TAG, "Optional status.json fetch skipped: ${e.message}")
                }
            }

            val savedSha = prefs.getString(KEY_KMZ_SHA256, "") ?: ""
            if (!forceDownload && hasCachedKmz() && remoteSha.isNotBlank() && remoteSha == savedSha) {
                val nowHkt = nowHktTimestamp()
                val msg = "Up to date ($cadDate HKT)"
                saveState(msg, cadDate, rfzCount, azCount, nowHkt, savedSha)
                return getSavedState().copy(ok = true, message = msg)
            }

            val kmzBytes = httpGetBytes(getKmzUrl())
            val actualSha = sha256Hex(kmzBytes)
            if (remoteSha.isNotBlank() && !remoteSha.equals(actualSha, ignoreCase = true)) {
                throw IllegalStateException("KMZ SHA-256 mismatch (expected $remoteSha, got $actualSha)")
            }

            val targetFile = cachedKmzFile()
            val tmpFile = File(targetFile.parentFile, "$CACHE_FILENAME.tmp")
            FileOutputStream(tmpFile).use { it.write(kmzBytes) }

            // Validate KMZ ZIP contains non-empty doc.kml before atomic replace
            ZipFile(tmpFile).use { zf ->
                val docEntry = zf.getEntry("doc.kml")
                    ?: throw IllegalStateException("Downloaded KMZ missing doc.kml")
                if (docEntry.size == 0L) {
                    throw IllegalStateException("Downloaded KMZ doc.kml is empty")
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }

            importCachedKmzIntoAtak()

            val nowHkt = nowHktTimestamp()
            val msg = "Updated ($cadDate HKT, ${kmzBytes.size / 1024} KB)"
            saveState(msg, cadDate, rfzCount, azCount, nowHkt, actualSha)
            getSavedState().copy(ok = true, message = msg)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync HK CAD RFZ", e)
            val fallbackNote = if (hasCachedKmz()) " (using cached overlay)" else ""
            val errMsg = "Sync failed: ${e.message}$fallbackNote"
            prefs.edit().putString(KEY_LAST_MSG, errMsg).apply()
            getSavedState().copy(ok = false, message = errMsg)
        }
    }

    /**
     * Imports the locally cached KMZ into ATAK's Overlay Manager.
     * ATAK automatically renders RFZ_FOLDER (red) and AZ_FOLDER (amber) as toggleable sub-layers.
     */
    fun importCachedKmzIntoAtak() {
        val file = cachedKmzFile()
        if (!file.exists()) return
        val importIntent = Intent(ImportExportMapComponent.ACTION_IMPORT_DATA).apply {
            putExtra(ImportExportMapComponent.EXTRA_URI, Uri.fromFile(file).toString())
            putExtra(ImportExportMapComponent.EXTRA_CONTENT_TYPE, "KML")
            putExtra(ImportExportMapComponent.EXTRA_MIME_TYPE, "application/vnd.google-earth.kmz")
            putExtra(ImportExportMapComponent.EXTRA_SHOW_NOTIFICATIONS, false)
        }
        AtakBroadcast.getInstance().sendBroadcast(importIntent)
    }

    private fun httpGetBytes(urlString: String): ByteArray {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 45_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "hk-cad-rfz-atak-plugin/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code from $urlString")
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun saveState(
        msg: String,
        cadDate: String,
        rfzCount: Int,
        azCount: Int,
        nowHkt: String,
        sha256: String
    ) {
        prefs.edit()
            .putString(KEY_LAST_MSG, msg)
            .putString(KEY_CAD_DATE, cadDate)
            .putInt(KEY_RFZ_COUNT, rfzCount)
            .putInt(KEY_AZ_COUNT, azCount)
            .putString(KEY_LAST_SYNC, nowHkt)
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .putString(KEY_KMZ_SHA256, sha256)
            .apply()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun todayHktString(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Hong_Kong")
    }.format(Date())

    private fun nowHktTimestamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm 'HKT'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Hong_Kong")
    }.format(Date())

    companion object {
        private const val TAG = "RfzRepository"
        private const val PREFS_NAME = "hk_cad_rfz_prefs"
        private const val CACHE_FILENAME = "hk_cad_rfz_latest.kmz"
        private const val KEY_KMZ_URL = "kmz_url"
        private const val KEY_LAST_MSG = "last_msg"
        private const val KEY_CAD_DATE = "cad_date"
        private const val KEY_RFZ_COUNT = "rfz_count"
        private const val KEY_AZ_COUNT = "az_count"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_KMZ_SHA256 = "kmz_sha256"
        private const val TWELVE_HOURS_MS = 12L * 60L * 60L * 1000L
    }
}
