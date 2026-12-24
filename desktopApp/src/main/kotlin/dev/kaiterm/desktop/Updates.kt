package dev.kaiterm.desktop

import kotlinx.serialization.json.*
import java.awt.Desktop
import java.awt.Window
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.swing.JOptionPane

private const val RELEASES_REPO = "kaiterm-dev/KaiTerm"
private const val RELEASE_API_URL = "https://api.github.com/repos/$RELEASES_REPO/releases/latest"
private const val SKIPPED_KEY = "skipped_update_version"

/** Version baked in by Gradle from packageVersion (see generateVersionResource). */
val appVersion: String = object {}.javaClass.getResourceAsStream("/kaiterm-version.txt")?.bufferedReader()?.readText()?.trim().orEmpty().ifEmpty { "0.0.0" }

/** Package format (mac-dmg, linux-deb, ...) baked in by -PappVersionType; "dev" for unpackaged runs. */
val appPackageFormat: String = object {}.javaClass.getResourceAsStream("/kaiterm-package-format.txt")?.bufferedReader()?.readText()?.trim().orEmpty().ifEmpty { "dev" }

data class AvailableUpdate(val version: String, val assetName: String, val downloadUrl: String)

/** Returns the newer release for this platform, or null when up to date, skipped, offline or no compatible asset. */
fun checkForUpdate(skippedVersion: String): AvailableUpdate? = runCatching {
    val request = HttpRequest.newBuilder(URI(RELEASE_API_URL)).timeout(Duration.ofSeconds(7)).header("Accept", "application/vnd.github+json").build()
    val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    if (response.statusCode() != 200) return null
    val release = Json.parseToJsonElement(response.body()).jsonObject
    val latest = normalizeVersion(release["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty())
    if (latest.isEmpty() || latest == normalizeVersion(skippedVersion) || compareVersions(latest, appVersion) <= 0) return null
    val (prefix, extension) = updateAssetPattern()
    release["assets"]?.jsonArray?.map { it.jsonObject }
        ?.firstOrNull { asset -> asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase().let { it.startsWith(prefix) && it.endsWith(extension) } }
        ?.let { AvailableUpdate(latest, it["name"]!!.jsonPrimitive.content, it["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return null) }
}.getOrNull()

/** Asks the user (Cancel / Download / Skip Release) and acts on the answer. Call on the UI thread. */
fun promptForUpdate(update: AvailableUpdate, store: DesktopWorkspaceStore, parent: Window) {
    val choice = JOptionPane.showOptionDialog(
        parent,
        "KaiTerm ${update.version} is available.\n\nCurrent version: $appVersion\n\nDownload ${update.assetName}?",
        "KaiTerm update available",
        JOptionPane.DEFAULT_OPTION,
        JOptionPane.INFORMATION_MESSAGE,
        null,
        arrayOf("Cancel", "Download", "Skip Release"),
        "Download"
    )
    when (choice) {
        1 -> openTrustedDownload(update.downloadUrl)
        2 -> store.updateCache(mapOf(SKIPPED_KEY to JsonPrimitive(update.version)))
    }
}

fun skippedUpdateVersion(store: DesktopWorkspaceStore): String = store.loadCache()[SKIPPED_KEY]?.jsonPrimitive?.contentOrNull.orEmpty()

private fun openTrustedDownload(rawUrl: String) {
    val url = runCatching { URI(rawUrl) }.getOrNull()
    val trusted = url != null && url.scheme == "https" && url.host == "github.com" && url.path.startsWith("/$RELEASES_REPO/releases/")
    runCatching { Desktop.getDesktop().browse(if (trusted) url else URI("https://kaiterm.dev/#download")) }
}

/** Lowercase asset name prefix and extension, matching the release files' KaiTerm-<OS>-<version>-<arch>.<ext> names. */
private fun updateAssetPattern(): Pair<String, String> {
    when (appPackageFormat) {
        "mac-dmg" -> return "kaiterm-macos-" to ".dmg"
        "mac-zip" -> return "kaiterm-macos-" to ".zip"
        "linux-appimage" -> return "kaiterm-linux-" to ".appimage"
        "linux-deb" -> return "kaiterm-linux-" to ".deb"
        "linux-flatpak" -> return "kaiterm-linux-" to ".flatpak"
        "linux-snap" -> return "kaiterm-linux-" to ".snap"
        "linux-rpm" -> return "kaiterm-linux-" to ".rpm"
        "linux-tar" -> return "kaiterm-linux-" to ".tar.gz"
        "windows-setup" -> return "kaiterm-windows-setup-" to ".exe"
        "windows-portable" -> return "kaiterm-windows-portable-" to ".zip"
    }
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.startsWith("mac") -> "kaiterm-macos-" to ".dmg"
        os.startsWith("win") -> "kaiterm-windows-setup-" to ".exe"
        else -> "kaiterm-linux-" to ".deb"
    }
}

private fun normalizeVersion(version: String) = version.trim().removePrefix("v").removePrefix("V")

internal fun compareVersions(a: String, b: String): Int {
    fun parts(v: String) = normalizeVersion(v).split('.', '+', '-').mapNotNull { it.toIntOrNull() }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val diff = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
        if (diff != 0) return diff
    }
    return 0
}
