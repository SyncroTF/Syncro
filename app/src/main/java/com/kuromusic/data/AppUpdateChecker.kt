package com.kuromusic.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.kuromusic.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File

/**
 * Syncro ships as a sideloaded APK off GitHub Releases rather than through
 * a store, so there's nothing to push an update notice on its own — this
 * polls the repo's "latest release" once per launch and compares its tag
 * against the running build.
 *
 * The update itself is also handled here: the release's `.apk` asset is
 * downloaded into the app's cache and handed to the system package installer,
 * so the whole round trip stays inside the app instead of bouncing out to a
 * browser.
 */
object AppUpdateChecker {

    data class UpdateInfo(
        val version: String,
        val releaseUrl: String,
        val apkUrl: String?,
        /** The release's own Markdown body, shown as this update's "what's new". */
        val notes: String?,
    )

    private const val CACHE_SUBDIR = "updates"

    private val RELEASES_URL =
        "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=10"

    private val json = Json { ignoreUnknownKeys = true }

    private val _available = MutableStateFlow<UpdateInfo?>(null)
    val available = _available.asStateFlow()

    /** Where this update's APK download currently stands, for the dialog's progress row. */
    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Downloading(val fraction: Float) : DownloadState
        data class Ready(val file: File) : DownloadState
        data class Failed(val message: String) : DownloadState
    }

    private val _download = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val download = _download.asStateFlow()

    /** Set from the UI thread when the user cancels; polled between network reads. */
    @Volatile
    private var downloadCancelled = false

    /** Looks up the latest release of Syncro's own repo, when the build names one. */
    suspend fun check() = withContext(Dispatchers.IO) {
        if (!BuildConfig.ENABLE_SELF_UPDATER) return@withContext
        runCatching {
            val request = Request.Builder().url(RELEASES_URL).build()
            val body = Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            } ?: return@runCatching
            // The list, not "latest": that one leaves out pre-releases, which betas are.
            val releases = json.parseToJsonElement(body) as? JsonArray ?: return@runCatching
            val onBeta = parseVersion(BuildConfig.VERSION_NAME).preRelease.isNotEmpty()
            val release = releases.mapNotNull { it as? JsonObject }.firstOrNull { entry ->
                entry["draft"]?.jsonPrimitive?.booleanOrNull != true &&
                    (onBeta || entry["prerelease"]?.jsonPrimitive?.booleanOrNull != true)
            } ?: return@runCatching
            val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@runCatching
            val url = release["html_url"]?.jsonPrimitive?.contentOrNull ?: return@runCatching
            val apkUrl = apkAssetUrl(release)
            val notes = release["body"]?.jsonPrimitive?.contentOrNull
            val latest = tag.removePrefix("v")
            if (isNewer(latest, BuildConfig.VERSION_NAME)) {
                _available.value = UpdateInfo(latest, url, apkUrl, notes)
            }
        }
    }

    /**
     * Wipes any APK left over from a previous run. Called once at cold start
     * so a downloaded update is only ever "Install Now" for the session that
     * downloaded it — the next launch starts clean rather than trying to work
     * out whether a leftover file is still good.
     */
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * Picks this app's APK among a release's files. Any name Gradle produces is accepted
     * ("Syncro.apk", "Syncro-arm64-v8a.apk") as well as a renamed one
     * ("Syncro-v1.0.0-beta.1.apk"); other apps and test builds are left alone. The universal
     * APK is taken first, as it installs anywhere; failing that, the one for this phone's ABI.
     * With neither, [UpdateInfo.apkUrl] stays null and the releases page is opened instead.
     */
    private fun apkAssetUrl(release: JsonObject): String? = runCatching {
        val prefix = BuildConfig.UPDATE_APK_PREFIX.removeSuffix("-")
        val ours = Regex("${Regex.escape(prefix)}([-_.].*)?\\.apk", RegexOption.IGNORE_CASE)
        val apks = release["assets"]?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { asset ->
                val name = asset["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val usable = ours.matches(name) && !TEST_BUILD.containsMatchIn(name) &&
                    asset["state"]?.jsonPrimitive?.contentOrNull == "uploaded"
                if (usable) name.lowercase().removeSuffix(".apk") to url else null
            }
            .orEmpty()
        apks.firstOrNull { (name, _) -> ABIS.none { it in name } }?.second
            ?: Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
                apks.firstOrNull { (name, _) -> name.endsWith(abi.lowercase()) }?.second
            }
    }.getOrNull()

    private val ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val TEST_BUILD = Regex("[-_](debug|dev|foss)(?=[-_.])", RegexOption.IGNORE_CASE)

    /**
     * Streams the current update's APK into the app cache, reporting progress
     * through [download]. A finished file survives a cancelled dialog: until
     * the state is reset, "Install Now" comes straight back without a second
     * download.
     */
    suspend fun downloadApk(context: Context): Unit = withContext(Dispatchers.IO) {
        if (!BuildConfig.ENABLE_SELF_UPDATER) return@withContext
        val info = _available.value ?: return@withContext
        val url = info.apkUrl ?: return@withContext
        downloadCancelled = false
        _download.value = DownloadState.Downloading(0f)

        runCatching {
            val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
            // Drop anything left over from an earlier attempt.
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "syncro-${info.version}.apk")

            val request = Request.Builder().url(url).build()
            Http.client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
                val body = response.body ?: error("Empty download body")
                val total = body.contentLength().takeIf { it > 0 }

                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var readTotal = 0L
                        while (true) {
                            if (downloadCancelled) {
                                _download.value = DownloadState.Idle
                                return@withContext
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            readTotal += read
                            total?.let {
                                _download.value =
                                    DownloadState.Downloading((readTotal.toFloat() / it).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            _download.value = DownloadState.Ready(target)
        }.onFailure { error ->
            _download.value = if (downloadCancelled) {
                DownloadState.Idle
            } else {
                DownloadState.Failed(error.message ?: "Download failed")
            }
        }
    }

    /** Stops an in-flight download; the next read loop sees this and bails. */
    fun cancelDownload() {
        downloadCancelled = true
    }

    /** Back to square one after a failure, so the dialog offers Download again. */
    fun resetDownload() {
        _download.value = DownloadState.Idle
    }

    /**
     * Hands a downloaded APK to the system installer.
     *
     * Sideloaded apps need the user's blessing per app ("install unknown apps");
     * without it the installer intent silently does nothing on most ROMs, so
     * the user is sent to that one switch first and taps Install again after.
     * Some TV builds have no such settings screen; there the installer is
     * launched anyway and shows its own "not allowed" prompt with a way in.
     */
    fun installApk(context: Context, file: File) {
        if (!BuildConfig.ENABLE_SELF_UPDATER) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val opened = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                ),
        )
    }

    /** A version split into its numeric dotted parts and its "-beta.2" style suffix, if any. */
    private data class ParsedVersion(val parts: List<Int>, val preRelease: String)

    private fun parseVersion(raw: String): ParsedVersion {
        val base = raw.substringBefore('-')
        return ParsedVersion(base.split(".").map { it.toIntOrNull() ?: 0 }, raw.substringAfter('-', ""))
    }

    /**
     * Numeric, dot-separated comparison ("1.10" outranks "1.9"). On equal numbers a
     * plain release outranks a beta, and "beta.10" outranks "beta.2".
     */
    private fun isNewer(latest: String, current: String): Boolean {
        val l = parseVersion(latest)
        val c = parseVersion(current)
        for (i in 0 until maxOf(l.parts.size, c.parts.size)) {
            val a = l.parts.getOrElse(i) { 0 }
            val b = c.parts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        if (l.preRelease.isEmpty() || c.preRelease.isEmpty()) {
            return l.preRelease.isEmpty() && c.preRelease.isNotEmpty()
        }
        val left = l.preRelease.split('.')
        val right = c.preRelease.split('.')
        for (i in 0 until minOf(left.size, right.size)) {
            val a = left[i].toIntOrNull()
            val b = right[i].toIntOrNull()
            val order = if (a != null && b != null) a.compareTo(b) else left[i].compareTo(right[i])
            if (order != 0) return order > 0
        }
        return left.size > right.size
    }
}
