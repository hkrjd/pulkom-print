package com.otgprint.app

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.otgprint.app.core.Versions
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * App updates, from the releases of the app's GitHub repository. The newest release's tag is its
 * version name ("v1.2.0") and its .apk file is the app. Nothing is downloaded or installed until
 * the user asks; Android itself refuses any file not signed with this app's own key.
 */
object Updater {
    const val REPO = "hkrjd/pulkom-print"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val DAY = 24 * 60 * 60 * 1000L

    class Release(val version: String, val notes: String, val url: String, val size: Long)

    var available by mutableStateOf<Release?>(null)
    var checking by mutableStateOf(false)

    /** 0 to 1 while the update is coming down. */
    var progress by mutableStateOf<Float?>(null)

    /** The downloaded update, ready for Android's installer. */
    var ready by mutableStateOf<File?>(null)
    var message by mutableStateOf<String?>(null)

    fun installed(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    /** Looks for a newer version. Unasked ([byUser] false) it looks at most once a day and stays silent if it finds nothing. */
    fun check(context: Context, byUser: Boolean) {
        val app = context.applicationContext
        if (checking || progress != null) return
        val now = System.currentTimeMillis()
        if (!byUser && now - prefs(app).getLong("lastCheck", 0) < DAY) return
        checking = true
        if (byUser) message = null
        Thread({
            try {
                val conn = URL(LATEST).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "PulKom-Print-app")
                val code = conn.responseCode
                if (code == 404) {
                    // The repository has no release yet.
                    available = null
                    if (byUser) message = "You have the latest version."
                } else if (code != 200) throw IOException("GitHub answered $code")
                else {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val version = json.optString("tag_name")
                    val assets = json.optJSONArray("assets")
                    var apk: JSONObject? = null
                    for (i in 0 until (assets?.length() ?: 0)) {
                        val a = assets!!.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk", ignoreCase = true)) { apk = a; break }
                    }
                    val url = apk?.optString("browser_download_url").orEmpty()
                    val newer = Versions.isNewer(version, installed(app)) && url.startsWith("https://github.com/$REPO/")
                    available = if (newer) Release(version.removePrefix("v"), json.optString("body").trim(), url, apk!!.optLong("size")) else null
                    if (byUser && !newer) message = "You have the latest version."
                }
                prefs(app).edit().putLong("lastCheck", now).apply()
            } catch (e: Exception) {
                if (byUser) message = "Could not look for updates. Check your internet connection."
            } finally {
                checking = false
            }
        }, "update-check").start()
    }

    /** Brings the update down, checks it really is this app, and hands it to Android's installer. */
    fun download(context: Context) {
        val app = context.applicationContext
        val release = available ?: return
        if (progress != null) return
        progress = 0f
        message = null
        Thread({
            val dir = File(app.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "PulKom-Print-${release.version}.apk")
            try {
                val conn = URL(release.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", "PulKom-Print-app")
                if (conn.responseCode != 200) throw IOException("GitHub answered ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.size
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) progress = (done.toFloat() / total).coerceIn(0f, 1f)
                        }
                    }
                }
                val info = app.packageManager.getPackageArchiveInfo(file.path, 0)
                if (info == null || info.packageName != app.packageName) throw IOException("not this app")
                ready = file
                if (AppState.visible) install(app)
            } catch (e: Exception) {
                file.delete()
                message = "The update could not be downloaded. Check your internet connection and try again."
            } finally {
                progress = null
            }
        }, "update-download").start()
    }

    /** Opens Android's own "Update this app?" screen. The first time, Android asks to allow this app to install updates. */
    fun install(context: Context) {
        val file = ready ?: return
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { message = "Android could not open the installer." }
    }
}

/** On the Home screen when a newer version is waiting. */
@Composable
internal fun UpdateCard() {
    val context = LocalContext.current
    val release = Updater.available ?: return
    val progress = Updater.progress
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Update available: version ${release.version}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            if (release.notes.isNotEmpty()) {
                Text(release.notes.take(300), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            when {
                progress != null -> {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading: ${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Updater.ready != null -> Button(onClick = { Updater.install(context) }, modifier = Modifier.fillMaxWidth()) { Text("Install update") }
                else -> Button(enabled = AppState.job !is JobState.Running, onClick = { Updater.download(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (release.size > 0) "Update now (%.1f MB)".format(release.size / 1_000_000f) else "Update now")
                }
            }
        }
    }
}

/** The line at the foot of the Home screen: which version this is, and a way to look for a newer one. */
@Composable
internal fun VersionLine() {
    val context = LocalContext.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Version ${Updater.installed(context)}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            TextButton(enabled = !Updater.checking && Updater.progress == null, onClick = { Updater.check(context, byUser = true) }) {
                Text(if (Updater.checking) "Checking…" else "Check for updates")
            }
        }
        Updater.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
