package dev.kaiterm.desktop

import androidx.compose.runtime.*
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.UUID
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal data class RunningFileTransfer(
    val id: String,
    val session: LocalTerminalSession,
    val direction: SessionFileTransferDirection,
    val source: String,
    val destination: String,
    val job: Job
)
internal data class RemoteDownloadBrowser(
    val session: LocalTerminalSession,
    val directory: String = ".",
    val entries: List<SessionRemoteFile> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null
)
internal class SessionFileTransfers(
    private val store: DesktopWorkspaceStore?,
    private val fileTransferScope: CoroutineScope
) {
    val runningFileTransfers = mutableStateListOf<RunningFileTransfer>()
    var fileTransferMessage by mutableStateOf<String?>(null)
    var remoteDownloadBrowser by mutableStateOf<RemoteDownloadBrowser?>(null)

    private fun chooseTransferFile(title: String, mode: Int, defaultName: String? = null): File? {
        val cacheKey = if (mode == FileDialog.SAVE) "download_directory" else "upload_directory"
        val dialog = FileDialog(null as Frame?, title, mode).apply {
            directory = store?.loadCache()?.get(cacheKey)?.jsonPrimitive?.contentOrNull?.let(::File)
                ?.takeIf(File::isDirectory)?.path ?: File(System.getProperty("user.home")).takeIf(File::isDirectory)?.path
            file = defaultName
        }
        dialog.isVisible = true
        return dialog.file?.let {
            File(dialog.directory, it).also { selected ->
                selected.absoluteFile.parent?.let { directory ->
                    store?.updateCache(mapOf(cacheKey to JsonPrimitive(directory)))
                }
            }
        }
    }

    private fun remotePath(title: String, prompt: String, defaultValue: String): String? =
        (JOptionPane.showInputDialog(null, prompt, title, JOptionPane.PLAIN_MESSAGE, null, null, defaultValue) as? String)
            ?.trim()
            ?.takeIf(String::isNotEmpty)

    private fun startSessionFileTransfer(session: LocalTerminalSession, direction: SessionFileTransferDirection, local: File, remote: String) {
        val id = UUID.randomUUID().toString()
        val job = fileTransferScope.launch {
            val message = runCatching {
                transferSessionFile(session, direction, local, remote, overwriteLocal = direction == SessionFileTransferDirection.DOWNLOAD, confirmRemoteOverwrite = {
                    var confirmed = false
                    SwingUtilities.invokeAndWait {
                        confirmed = JOptionPane.showConfirmDialog(null, "Replace the existing remote file?\n$remote", "Upload file", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION
                    }
                    if (!confirmed) throw CancellationException("Upload cancelled.")
                    true
                })
            }.fold(onSuccess = { it }, onFailure = { if (it is CancellationException) null else "File transfer failed: ${it.message ?: it}" })
            SwingUtilities.invokeLater {
                runningFileTransfers.removeAll { it.id == id }
                fileTransferMessage = message
            }
        }
        runningFileTransfers += RunningFileTransfer(id, session, direction, if (direction == SessionFileTransferDirection.DOWNLOAD) remote else local.path, if (direction == SessionFileTransferDirection.DOWNLOAD) local.path else remote, job)
    }

    fun interruptFileTransfer(transfer: RunningFileTransfer) {
        transfer.session.abortAiCommand()
        transfer.job.cancel()
    }

    fun showTransfers() { fileTransferMessage = null; remoteDownloadBrowser = null; transferManagerOpen = true }
    var transferManagerOpen by mutableStateOf(false)

    private fun browseRemoteDirectory(session: LocalTerminalSession, directory: String) {
        remoteDownloadBrowser = RemoteDownloadBrowser(session, directory)
        fileTransferScope.launch {
            val result = runCatching { listSessionRemoteFiles(session, directory) }
            SwingUtilities.invokeLater {
                remoteDownloadBrowser = RemoteDownloadBrowser(session, directory, result.getOrDefault(emptyList()), false, result.exceptionOrNull()?.message)
            }
        }
    }

    fun openRemoteDownloadBrowser(session: LocalTerminalSession) = browseRemoteDirectory(session, ".")

    fun browseRemoteDownloadDirectory(directory: String) {
        remoteDownloadBrowser?.let { browseRemoteDirectory(it.session, directory) }
    }

    fun selectRemoteDownload(path: String) {
        val browser = remoteDownloadBrowser ?: return
        remoteDownloadBrowser = null
        val local = chooseTransferFile("Download file", FileDialog.SAVE, path.substringAfterLast('/').ifBlank { "download" }) ?: return
        startSessionFileTransfer(browser.session, SessionFileTransferDirection.DOWNLOAD, local, path)
    }

    fun uploadFile(session: LocalTerminalSession) {
        val local = chooseTransferFile("Upload file", FileDialog.LOAD) ?: return
        val remote = remotePath("Upload file", "Remote destination path:", local.name) ?: return
        startSessionFileTransfer(session, SessionFileTransferDirection.UPLOAD, local, remote)
    }

    fun downloadFile(session: LocalTerminalSession) {
        openRemoteDownloadBrowser(session)
    }
}
