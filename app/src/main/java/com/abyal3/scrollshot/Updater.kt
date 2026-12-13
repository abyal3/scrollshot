package com.abyal3.scrollshot

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Updater {
    private const val REPO = "abyal3/scrollshot"

    data class Release(val tag: String, val versionCode: Int, val apkApiUrl: String, val notes: String)

    private fun open(url: String, token: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 30000
            instanceFollowRedirects = false
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "scrollshot-app")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }

    /** Blocking. Returns the latest release, or throws with a readable message. */
    fun latest(token: String): Release {
        val c = open("https://api.github.com/repos/$REPO/releases/latest", token, "application/vnd.github+json")
        val code = c.responseCode
        if (code == 401) throw Exception("Token rejected (401) – check it in settings")
        if (code == 404) throw Exception("No release found yet")
        if (code == 403) throw Exception("GitHub rate limit – add a token")
        if (code != 200) throw Exception("GitHub answered $code")
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        val tag = json.getString("tag_name")
        val vc = tag.filter { it.isDigit() }.toIntOrNull() ?: 0
        val assets = json.getJSONArray("assets")
        var apk: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name").endsWith(".apk")) { apk = a.getString("url"); break }
        }
        return Release(tag, vc, apk ?: throw Exception("Release $tag has no APK"), json.optString("body"))
    }

    /** Blocking. Downloads the APK, following GitHub's redirect without sending the token on. */
    fun download(context: Context, token: String, release: Release, progress: (Int) -> Unit): File {
        var c = open(release.apkApiUrl, token, "application/octet-stream")
        var hops = 0
        while (c.responseCode in 300..399 && hops < 5) {
            val next = c.getHeaderField("Location")
            c.disconnect()
            c = open(next, "", "application/octet-stream")
            hops++
        }
        if (c.responseCode != 200) throw Exception("Download failed (${c.responseCode})")
        val total = c.contentLengthLong
        val file = File(context.cacheDir, "update.apk")
        c.inputStream.use { inp ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val p = (done * 100 / total).toInt()
                        if (p != last) { last = p; progress(p) }
                    }
                }
            }
        }
        return file
    }

    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { inp ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    inp.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, InstallReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pi.intentSender)
        }
    }
}
