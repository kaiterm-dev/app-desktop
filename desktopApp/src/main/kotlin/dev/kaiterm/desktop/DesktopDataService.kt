package dev.kaiterm.desktop

import dev.kaiterm.shared.sync.AccountApi
import dev.kaiterm.shared.sync.BackupCodec
import dev.kaiterm.shared.sync.PlainDocumentCodec
import dev.kaiterm.shared.sync.SyncCrypto
import dev.kaiterm.shared.sync.SyncEngine
import dev.kaiterm.shared.sync.SyncOutcome
import dev.kaiterm.shared.sync.SyncSession
import dev.kaiterm.shared.sync.mergeCsvImport
import dev.kaiterm.shared.sync.preserveLocalOnlyConfig
import dev.kaiterm.shared.sync.CONNECTIONS_CSV_TEMPLATE
import dev.kaiterm.shared.sync.ConnectionCsvExporter
import dev.kaiterm.shared.sync.ConnectionCsvImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jetbrains.nativecerts.NativeTrustedCertificates
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Desktop
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

internal fun enableSystemCertificateAuthorities() {
    val systemStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        NativeTrustedCertificates.getCustomOsSpecificTrustedCertificates().forEachIndexed { index, certificate ->
            setCertificateEntry("system-$index", certificate)
        }
    }
    val stores = mutableListOf<KeyStore?>(null)
    if (systemStore.size() > 0) stores += systemStore
    val storeType = when {
        isMac -> "KeychainStore"
        System.getProperty("os.name").startsWith("Windows", true) -> "Windows-ROOT"
        else -> null
    }
    if (storeType != null) stores += KeyStore.getInstance(storeType).apply { load(null, null) }
    val trustManager = CompositeTrustManager(stores.map(::defaultTrustManager))
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
    SSLContext.setDefault(context)
    HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
}

private fun defaultTrustManager(store: KeyStore?): X509ExtendedTrustManager =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(store)
        trustManagers.filterIsInstance<X509ExtendedTrustManager>().single()
    }

internal class CompositeTrustManager(private val delegates: List<X509ExtendedTrustManager>) : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        checkTrusted { it.checkClientTrusted(chain, authType) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        checkTrusted { it.checkServerTrusted(chain, authType) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        checkTrusted { it.checkClientTrusted(chain, authType, socket) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        checkTrusted { it.checkServerTrusted(chain, authType, socket) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        checkTrusted { it.checkClientTrusted(chain, authType, engine) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        checkTrusted { it.checkServerTrusted(chain, authType, engine) }

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        delegates.flatMap { it.acceptedIssuers.asList() }.distinct().toTypedArray()

    private inline fun checkTrusted(check: (X509ExtendedTrustManager) -> Unit) {
        var failure: CertificateException? = null
        for (delegate in delegates) {
            try {
                check(delegate)
                return
            } catch (error: CertificateException) {
                failure = error
            }
        }
        throw failure ?: CertificateException("No certificate trust manager is available.")
    }
}

/** The desktop's sync session: state in sync-state.json, tokens and passphrase protected by the local settings key. */
internal class DesktopSyncSession(private val state: DesktopSyncState) : SyncSession {
    override fun load() = state.load()
    override fun update(values: Map<String, JsonElement?>) { state.update(values) }
    override fun clear() = state.clear()
    override fun protect(value: String, field: String): JsonElement = state.encrypt(value, field)
    override fun unprotect(value: JsonElement?, field: String) = state.decrypt(value, field)
    override suspend fun <T> withRefreshLock(failedAccessToken: String, block: suspend () -> T) = state.withRefreshLock(failedAccessToken, block)
}

class DesktopDataService internal constructor(
    private val syncState: DesktopSyncState,
    serverUrl: String
) {
    constructor(configDirectory: Path, serverUrl: String = "https://api.kaiterm.dev") :
        this(DesktopSyncState(configDirectory), serverUrl)

    var useDarkDialogs: Boolean = true
    // The cloud sync state machine is the one Android runs; this class adds the desktop's dialogs and files around it.
    private val engine = SyncEngine(DesktopSyncSession(syncState), PlainDocumentCodec, AccountApi(serverUrl), SyncCrypto.cipher, System::currentTimeMillis, ::deviceName)

    val signedIn: Boolean get() = engine.signedIn
    val hasSyncPassphrase: Boolean get() = engine.hasPassphrase
    val canSync: Boolean get() = engine.canSync
    val syncErrorMessage: String? get() = engine.syncErrorMessage
    val accountEmail: String? get() = engine.accountEmail

    suspend fun startEmail(email: String) = engine.startEmail(email)

    suspend fun verifyEmail(email: String, code: String): String =
        engine.verifyEmail(email, code)["user"]?.jsonObject?.get("email")?.jsonPrimitive?.contentOrNull ?: email.trim()

    suspend fun loginWithRecoveryCode(email: String, recoveryCode: String): String =
        engine.loginWithRecoveryCode(email, recoveryCode)["user"]?.jsonObject?.get("email")?.jsonPrimitive?.contentOrNull ?: email.trim()

    suspend fun signInWithPasskey() = completePasskeyFlow(engine.startPasskeyLogin(), saveLogin = true)

    fun enterPasskeyCode(code: String) = engine.enterPasskeyCode(code)

    suspend fun enrollPasskey(replace: Boolean = false) = completePasskeyFlow(engine.startPasskeyEnrollment(replace), saveLogin = false)

    fun resetLocalCredentials() = engine.resetLocalCredentials()

    suspend fun saveSyncPassphrase(passphrase: String) = engine.saveSyncPassphrase(passphrase)

    suspend fun logout() = engine.logout()

    private suspend fun completePasskeyFlow(start: JsonObject, saveLogin: Boolean) {
        val browserUrl = start["browser_url"]?.jsonPrimitive?.contentOrNull ?: error("The account server did not provide a passkey URL.")
        withContext(Dispatchers.IO) { Desktop.getDesktop().browse(URI(browserUrl)) }
        val flowId = start["flow_id"]?.jsonPrimitive?.contentOrNull ?: error("Passkey flow is missing its ID.")
        val pollToken = start["poll_token"]?.jsonPrimitive?.contentOrNull ?: error("Passkey flow is missing its token.")
        engine.pollPasskey(flowId, pollToken, saveLogin)
    }

    private fun deviceName(): String = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("KaiTerm")

    /** Replaces the local settings with the cloud copy. [persist] stores it before the sync state moves on (see [SyncEngine.download]). */
    suspend fun download(passphrase: String, localDocument: JsonObject, persist: (JsonObject) -> Unit = {}): JsonObject =
        engine.download(passphrase, localDocument) { persist(it) }

    suspend fun upload(document: JsonObject, passphrase: String, force: Boolean = true) {
        engine.upload(document, passphrase, force)
    }

    /** Syncs [document]; returns the cloud's document when it replaced the local one (stored through [persist]), null otherwise. */
    suspend fun sync(document: JsonObject, persist: (JsonObject) -> Unit = {}): JsonObject? {
        require(canSync) { "Open Account & Data and complete an initial cloud download or upload first." }
        return (engine.sync(document) { persist(it) } as? SyncOutcome.Downloaded)?.document
    }

    fun markLocalChange(document: JsonObject) = engine.markLocalChange(document)

    internal fun hashSyncDocument(document: JsonObject): String = engine.hashDocument(document)

    internal fun decryptSyncBlob(blob: JsonObject, password: String): JsonObject = SyncCrypto.decrypt(blob, password.toCharArray())

    suspend fun exportBackup(document: JsonObject, password: String): File? = withContext(Dispatchers.IO) {
        require(password.length >= 8) { "Backup passwords must be at least 8 characters." }
        // kaiterm-backup-<UTC yyyyMMddHHmmss>.json, the same name on every platform.
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now())
        val file = chooseFile("Export KaiTerm Backup", FileDialog.SAVE, "kaiterm-backup-$stamp.json") ?: return@withContext null
        file.writeText(BackupCodec(SyncCrypto.cipher).encode(document, password))
        setPrivatePermissions(file)
        file
    }

    suspend fun selectBackupForRestore(): File? = withContext(Dispatchers.IO) {
        chooseFile("Restore KaiTerm Backup", FileDialog.LOAD, null)
    }

    suspend fun restoreBackup(file: File, password: String, localDocument: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val restored = preserveLocalOnlyConfig(BackupCodec(SyncCrypto.cipher).decode(file.readText(), password), localDocument)
        restored
    }

    suspend fun importCsv(document: JsonObject): Triple<File, JsonObject, Int>? = withContext(Dispatchers.IO) {
        val file = chooseFile("Import Connections CSV", FileDialog.LOAD, null) ?: return@withContext null
        val imported = ConnectionCsvImporter.parse(file.readText()) { UUID.randomUUID().toString() }
        Triple(file, mergeCsvImport(document, imported), imported.skippedRows)
    }

    suspend fun exportCsv(document: JsonObject): File? = withContext(Dispatchers.IO) {
        require(document["config"] is JsonObject && document["connections"] is JsonArray) { "File must contain a KaiTerm settings object." }
        val file = chooseFile("Export Connections CSV", FileDialog.SAVE, "kaiterm-connections.csv") ?: return@withContext null
        file.writeText(ConnectionCsvExporter.export(document))
        setPrivatePermissions(file)
        file
    }

    suspend fun exportCsvTemplate(): File? = withContext(Dispatchers.IO) {
        val file = chooseFile("Export Connections CSV Template", FileDialog.SAVE, "kaiterm-connections-template.csv") ?: return@withContext null
        file.writeText(CONNECTIONS_CSV_TEMPLATE)
        file
    }

    private fun chooseFile(title: String, mode: Int, defaultName: String?): File? {
        if (isMac) MacWindowControls.setAppAppearance(useDarkDialogs)
        val dialog = FileDialog(null as Frame?, title, mode)
        dialog.file = defaultName
        dialog.isVisible = true
        val fileName = dialog.file ?: return null
        return File(dialog.directory, fileName)
    }

    private fun setPrivatePermissions(file: File) {
        runCatching {
            Files.setPosixFilePermissions(file.toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
        }
    }
}
