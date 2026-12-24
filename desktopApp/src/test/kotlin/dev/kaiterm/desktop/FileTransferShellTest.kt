package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.FileTransferSession
import dev.kaiterm.shared.ssh.RemoteFileEntry
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileTransferShellTest {
    /** In-memory server: paths are normalized the way the shell normalizes them. */
    private class FakeSession : FileTransferSession {
        val files = linkedMapOf("docs/readme.txt" to "hello".toByteArray(), "docs/.hidden" to ByteArray(0), "top.bin" to ByteArray(3))
        val directories = mutableSetOf("docs", "docs/empty")
        var closed = false
        /** Runs between the two chunks of "big.bin", so a test can interrupt a transfer in progress. */
        var duringBigDownload: () -> Unit = {}
        /** A file name that a hostile server adds to every listing. */
        var unsafeEntry: String? = null

        /** When set, the server resolves the login directory to this absolute path (and keys ignore it). */
        var login: String? = null
        val permissions = mutableMapOf<String, Int>()
        override var encrypted = true

        private fun key(path: String) = normalizeRemote(path).let { p -> login?.let { p.removePrefix(it) } ?: p }.trim('/').let { if (it == ".") "" else it }

        override suspend fun absolutePath(path: String): Result<String> = login?.let { Result.success(it) } ?: Result.failure(Exception("unsupported"))
        override suspend fun setPermissions(path: String, mode: Int): Result<Unit> { permissions[key(path)] = mode; return Result.success(Unit) }
        override suspend fun rename(from: String, to: String): Result<Unit> {
            val f = key(from); val t = key(to)
            val bytes = files.remove(f) ?: return Result.failure(Exception("No such file"))
            files[t] = bytes
            return Result.success(Unit)
        }

        override suspend fun list(path: String): Result<List<RemoteFileEntry>> {
            val base = key(path)
            if (base.isNotEmpty() && base !in directories) return Result.failure(Exception("No such directory"))
            fun child(p: String) = p.startsWith(if (base.isEmpty()) "" else "$base/") && p.removePrefix(if (base.isEmpty()) "" else "$base/").let { '/' !in it && it.isNotEmpty() }
            val dirs = directories.filter(::child).map { RemoteFileEntry(it.substringAfterLast('/'), it, true, 0, "drwxr-xr-x", 1_700_000_000) }
            val fileEntries = files.filterKeys(::child).map { (p, bytes) -> RemoteFileEntry(p.substringAfterLast('/'), p, false, bytes.size.toLong(), "-rw-r--r--", 1_700_000_000) }
            return Result.success(dirs + fileEntries + listOfNotNull(unsafeEntry?.let { RemoteFileEntry(it, it, false, 0, "-rw-r--r--", 1_700_000_000) }))
        }
        override suspend fun createDirectory(path: String): Result<Unit> { directories += key(path); return Result.success(Unit) }
        override suspend fun delete(path: String, directory: Boolean): Result<Unit> {
            val k = key(path)
            val removed = if (directory) directories.remove(k) else files.remove(k) != null
            return if (removed) Result.success(Unit) else Result.failure(Exception("No such file"))
        }
        override suspend fun download(path: String, onChunk: suspend (ByteArray, Int) -> Unit): Result<Unit> = runCatching {
            val bytes = files[key(path)] ?: error("No such file")
            onChunk(bytes, bytes.size)
            if (key(path) == "big.bin") { duringBigDownload(); onChunk(bytes, bytes.size) }
        }
        override suspend fun upload(path: String, nextChunk: suspend (ByteArray) -> Int): Result<Unit> = runCatching {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4)
            while (true) { val n = nextChunk(buffer); if (n <= 0) break; out.write(buffer, 0, n) }
            files[key(path)] = out.toByteArray()
        }
        override suspend fun close() { closed = true }
    }

    private class Harness(val session: FakeSession = FakeSession(), val local: File = Files.createTempDirectory("kt-shell").toFile()) {
        val output = StringBuilder()
        var exited = false
        val shell = FileTransferShell(session, "sftp> ", { output.append(it) }, { exited = true }, local)
        init { runBlocking { shell.start() } }
        fun type(text: String) = runBlocking { shell.receive(text) }
        fun command(line: String): String { output.clear(); type(line + "\r"); return output.toString().replace("\u001b[2K", "").replace("\r\n", "\n") }
    }

    @Test
    fun tokenizesQuotesAndEscapes() {
        assertEquals(listOf("get", "a b", "c"), tokenize("get \"a b\" c"))
        assertEquals(listOf("put", "x y"), tokenize("put x\\ y"))
        assertEquals(listOf("echo", "a b", "c d"), tokenize("echo 'a b' \"c d\""))
        assertEquals(listOf("a", ""), tokenize("a \"\""))
    }

    @Test
    fun normalizesRemotePaths() {
        assertEquals(".", normalizeRemote(""))
        assertEquals("a/c", normalizeRemote("a/b/../c"))
        assertEquals("..", normalizeRemote(".."))
        assertEquals("../x", normalizeRemote("../x"))
        assertEquals("/", normalizeRemote("/.."))
        assertEquals("/a", normalizeRemote("/a/./b/.."))
    }

    @Test
    fun listsChangesDirectoryAndReportsErrors() {
        val h = Harness()
        assertEquals("docs\ntop.bin\nsftp> ", h.command("ls").let { it.substringAfter("\n") })
        assertTrue(h.command("ls -a docs").contains(".hidden"))
        assertTrue(h.command("ls -l docs").contains("-rw-r--r--          5"))
        assertTrue(h.command("cd docs").endsWith("sftp> "))
        assertTrue(h.command("pwd").contains("Remote working directory: docs"))
        assertTrue(h.command("ls").contains("readme.txt"))
        assertTrue(h.command("cd ..").endsWith("sftp> "))
        assertTrue(h.command("pwd").contains("(login directory)"))
        assertTrue(h.command("cd nowhere").contains("Couldn't change directory: No such directory"))
        assertTrue(h.command("pwd").contains("(login directory)"))
    }

    @Test
    fun transfersFilesBothWays() {
        val h = Harness()
        assertTrue(h.command("get docs/readme.txt").contains("Downloaded 5 bytes"))
        assertEquals("hello", File(h.local, "readme.txt").readText())
        File(h.local, "up file.txt").writeText("0123456789")
        assertTrue(h.command("put \"up file.txt\" docs/up.txt").contains("Uploaded 10 bytes"))
        assertEquals("0123456789", h.session.files.getValue("docs/up.txt").decodeToString())
        assertTrue(h.command("get missing.txt").contains("Couldn't download missing.txt"))
        assertTrue(!File(h.local, "missing.txt").exists(), "a failed download must not leave a partial file")
    }

    @Test
    fun aFailedDownloadKeepsTheExistingLocalFile() {
        val h = Harness()
        File(h.local, "missing.txt").writeText("keep me")
        File(h.local, "readme.txt").writeText("old")

        assertTrue(h.command("get missing.txt").contains("Couldn't download missing.txt"))
        assertEquals("keep me", File(h.local, "missing.txt").readText())
        assertTrue(h.command("get docs/readme.txt").contains("Downloaded 5 bytes"))
        assertEquals("hello", File(h.local, "readme.txt").readText())
        assertEquals(listOf("missing.txt", "readme.txt"), h.local.list()!!.sorted(), "no temporary file is left behind")
    }

    @Test
    fun aRecursiveDownloadSkipsNamesThatLeaveTheTarget() {
        val h = Harness()
        h.session.unsafeEntry = "../escaped.txt"

        val text = h.command("get -r docs")

        assertTrue(text.contains("Skipping unsafe name ../escaped.txt"), text)
        assertTrue(!File(h.local, "escaped.txt").exists())
        assertEquals("hello", File(h.local, "docs/readme.txt").readText())
    }

    @Test
    fun managesRemoteFilesAndDirectories() {
        val h = Harness()
        h.command("mkdir fresh")
        assertTrue("fresh" in h.session.directories)
        h.command("rmdir fresh")
        assertTrue("fresh" !in h.session.directories)
        h.command("rm top.bin")
        assertTrue("top.bin" !in h.session.files)
        assertTrue(h.command("rm top.bin").contains("Couldn't delete top.bin: No such file"))
        assertTrue(h.command("frobnicate").contains("Invalid command"))
    }

    @Test
    fun editsTheLineAndRecallsHistory() {
        val h = Harness()
        h.type("lpwdx\u007f\r")                 // typo corrected with backspace
        assertTrue(h.output.contains("Local working directory"))
        h.output.clear()
        h.type("\u001b[A\r")                    // up arrow recalls the previous command
        assertTrue(h.output.contains("Local working directory"))
        h.output.clear()
        h.type("pw")
        h.type("d\u001b[D\u001b[D\u001b[C\r")   // cursor movement does not corrupt the line
        assertTrue(h.output.contains("Remote working directory"))
    }

    @Test
    fun byeAndCtrlDLeaveAndCtrlCClearsTheLine() {
        val h = Harness()
        h.type("half-typed\u0003")
        assertTrue(h.output.contains("^C"))
        h.type("pwd\r")
        assertTrue(h.output.contains("Remote working directory"), "the cleared line must not leak into the next command")
        h.command("bye")
        assertTrue(h.exited)
        val h2 = Harness()
        h2.type("\u0004")
        assertTrue(h2.exited)
    }

    @Test
    fun anInterruptedDownloadStopsAndDeletesThePartialFile() {
        val h = Harness()
        h.session.files["big.bin"] = ByteArray(8)
        h.session.duringBigDownload = { h.shell.abort() }
        val text = h.command("get big.bin")
        assertTrue(text.contains("Transfer interrupted."), text)
        assertTrue(!File(h.local, "big.bin").exists(), "the partial file must be removed")
        assertTrue(h.command("pwd").contains("Remote working directory"), "the shell keeps working after an interrupt")
    }

    @Test
    fun resolvesTheLoginDirectoryAndShowsAbsolutePaths() {
        val h = Harness(FakeSession().apply { login = "/home/u" })
        assertTrue(h.command("pwd").contains("Remote working directory: /home/u"))
        h.command("cd docs")
        assertTrue(h.command("pwd").contains("/home/u/docs"))
        assertTrue(h.command("ls").contains("readme.txt"))
        h.command("cd")
        assertTrue(h.command("pwd").contains("Remote working directory: /home/u\n"))
    }

    @Test
    fun warnsWhenTheConnectionIsNotEncrypted() {
        val session = FakeSession().apply { encrypted = false }
        val h = Harness(session)
        assertTrue(h.output.contains("not encrypted"))
        assertTrue(!Harness().output.contains("not encrypted"))
    }

    @Test
    fun renamesAndChangesPermissions() {
        val h = Harness()
        h.command("rename top.bin moved.bin")
        assertTrue("moved.bin" in h.session.files && "top.bin" !in h.session.files)
        h.command("chmod 640 moved.bin")
        assertEquals(416, h.session.permissions["moved.bin"])
        assertTrue(h.command("chmod 999 moved.bin").contains("usage: chmod"))
    }

    @Test
    fun wildcardsExpandInListGetAndRemove() {
        val h = Harness()
        h.session.files["a1.log"] = ByteArray(1); h.session.files["a2.log"] = ByteArray(2); h.session.files["b.txt"] = ByteArray(1)
        assertEquals(listOf("a1.log", "a2.log"), h.command("ls a*.log").lines().filter { it.startsWith("a") })
        h.command("get a*.log")
        assertTrue(File(h.local, "a1.log").exists() && File(h.local, "a2.log").exists() && !File(h.local, "b.txt").exists())
        h.command("rm a*.log")
        assertTrue(h.session.files.keys.none { it.endsWith(".log") })
        assertTrue(h.command("get zz*").contains("no match"))
    }

    @Test
    fun recursiveTransfersAndRemoval() {
        val h = Harness()
        h.command("get -r docs")
        assertEquals("hello", File(h.local, "docs/readme.txt").readText())
        assertTrue(File(h.local, "docs/empty").isDirectory)
        File(h.local, "tree/sub").mkdirs(); File(h.local, "tree/sub/x.txt").writeText("x"); File(h.local, "tree/y.txt").writeText("yy")
        h.command("put -r tree up")
        assertEquals("x", h.session.files.getValue("up/sub/x.txt").decodeToString())
        assertEquals("yy", h.session.files.getValue("up/y.txt").decodeToString())
        h.command("rm -r up")
        assertTrue(h.session.files.keys.none { it.startsWith("up/") } && "up" !in h.session.directories)
    }

    @Test
    fun globsMatchWholeNames() {
        assertTrue(globToRegex("*.txt").matches("a.txt"))
        assertTrue(!globToRegex("*.txt").matches("a.txt.bak"))
        assertTrue(globToRegex("f?.c").matches("fx.c"))
        assertTrue(globToRegex("[!a]x").matches("bx") && !globToRegex("[!a]x").matches("ax"))
    }
}
