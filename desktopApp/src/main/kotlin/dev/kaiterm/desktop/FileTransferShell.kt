package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.FileTransferSession
import dev.kaiterm.shared.ssh.RemoteFileEntry
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class TransferAborted : RuntimeException("Transfer interrupted.")

/**
 * An sftp/ftp-style command line over a [FileTransferSession], so SFTP and FTP can run in a terminal tab
 * without the external `sftp` and `ftp` programs. It does its own line editing: the terminal widget just
 * relays keystrokes in [receive] and shows whatever [emit] produces.
 *
 * Remote paths are absolute when the server can resolve the login directory (SFTP and FTP both can); otherwise they
 * stay relative to it and the working directory is tracked here.
 */
internal class FileTransferShell(
    private val session: FileTransferSession,
    private val prompt: String,
    private val emit: (String) -> Unit,
    private val onExit: () -> Unit,
    localStart: File = File(System.getProperty("user.home"))
) {
    private var loginDirectory = "."
    private var remoteCwd = "."
    private var localCwd = localStart
    private var line = ""
    private var cursor = 0
    private val history = mutableListOf<String>()
    private var historyIndex = 0
    private var pendingEscape = ""
    private var exited = false
    @Volatile private var abortRequested = false

    suspend fun start() {
        session.absolutePath(".").onSuccess { loginDirectory = it; remoteCwd = it }
        if (!session.encrypted) say("Warning: this connection is not encrypted.")
        emit(prompt)
    }

    /** Interrupts the running transfer (Ctrl+C); called from outside the input loop, which is busy transferring. */
    fun abort() { abortRequested = true }

    suspend fun receive(text: String) {
        val data = pendingEscape + text
        pendingEscape = ""
        var i = 0
        while (i < data.length && !exited) {
            val c = data[i]
            if (c == '\u001b') {
                val end = escapeEnd(data, i)
                if (end < 0) { pendingEscape = data.substring(i); return }
                handleEscape(data.substring(i, end))
                i = end
                continue
            }
            when {
                c == '\r' -> submit()
                c == '\u007f' || c == '\b' -> if (cursor > 0) { line = line.removeRange(cursor - 1, cursor); cursor--; redraw() }
                c == '\t' -> complete()
                c == '\u0003' -> { abortRequested = false; line = ""; cursor = 0; emit("^C\r\n$prompt") }
                c == '\u0004' -> if (line.isEmpty()) { emit("\r\n"); exit() }
                c == '\u0001' -> { cursor = 0; redraw() }
                c == '\u0005' -> { cursor = line.length; redraw() }
                c == '\u0015' -> { line = line.substring(cursor); cursor = 0; redraw() }
                c >= ' ' -> { line = line.substring(0, cursor) + c + line.substring(cursor); cursor++; redraw() }
            }
            i++
        }
    }

    private fun escapeEnd(data: String, start: Int): Int {
        if (start + 1 >= data.length) return -1
        return when (data[start + 1]) {
            '[' -> {
                var j = start + 2
                while (j < data.length && data[j] !in '@'..'~') j++
                if (j >= data.length) -1 else j + 1
            }
            'O' -> if (start + 2 < data.length) start + 3 else -1
            else -> start + 2
        }
    }

    private fun handleEscape(sequence: String) {
        when (sequence.removePrefix("\u001b[").removePrefix("\u001bO")) {
            "A" -> if (historyIndex > 0) { historyIndex--; replaceLine(history[historyIndex]) }
            "B" -> if (historyIndex < history.size) { historyIndex++; replaceLine(history.getOrElse(historyIndex) { "" }) }
            "C" -> if (cursor < line.length) { cursor++; redraw() }
            "D" -> if (cursor > 0) { cursor--; redraw() }
            "H", "1~" -> { cursor = 0; redraw() }
            "F", "4~" -> { cursor = line.length; redraw() }
            "3~" -> if (cursor < line.length) { line = line.removeRange(cursor, cursor + 1); redraw() }
        }
    }

    private enum class Target { REMOTE, REMOTE_DIRECTORY, LOCAL, LOCAL_DIRECTORY, NONE }

    private val commandNames = listOf(
        "bye", "exit", "quit", "help", "pwd", "lpwd", "cd", "lcd", "ls", "dir", "lls", "get", "mget", "put", "mput",
        "mkdir", "rmdir", "rm", "delete", "rename", "mv", "chmod"
    )

    private fun completionTarget(command: String, argIndex: Int): Target = when (command.lowercase()) {
        "cd", "rmdir" -> Target.REMOTE_DIRECTORY
        "ls", "dir", "mkdir", "rm", "delete", "rename", "mv" -> Target.REMOTE
        "chmod" -> if (argIndex >= 1) Target.REMOTE else Target.NONE
        "get", "mget" -> if (argIndex == 0) Target.REMOTE else Target.LOCAL
        "put", "mput" -> if (argIndex == 0) Target.LOCAL else Target.REMOTE
        "lcd" -> Target.LOCAL_DIRECTORY
        "lls" -> Target.LOCAL
        else -> Target.NONE
    }

    /** Tab: completes the command or the remote/local path being typed, and lists the choices when it cannot narrow them. */
    private suspend fun complete() {
        val before = line.substring(0, cursor)
        var start = 0
        var quote: Char? = null
        var i = 0
        while (i < before.length) {
            val c = before[i]
            when {
                c == '\\' && quote != '\'' -> i++
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> start = i + 1
            }
            i++
        }
        val raw = before.substring(start)
        val word = tokenize(raw).firstOrNull().orEmpty()
        val previous = tokenize(before.substring(0, start))
        val candidates: List<Pair<String, Boolean>>
        val directoryPart: String
        if (previous.isEmpty()) {
            directoryPart = ""
            candidates = commandNames.filter { it.startsWith(word) }.map { it to false }
        } else {
            val target = completionTarget(previous[0], previous.drop(1).count { !it.startsWith("-") || it.length == 1 })
            if (target == Target.NONE || word.startsWith("-")) return
            directoryPart = word.substring(0, word.lastIndexOf('/') + 1)
            val prefix = word.substring(directoryPart.length)
            if (hasWildcard(prefix)) return
            val entries = when (target) {
                Target.REMOTE, Target.REMOTE_DIRECTORY -> session.list(resolveRemote(directoryPart)).getOrNull()?.map { it.name to it.directory }
                else -> resolveLocal(directoryPart.ifEmpty { "." }).listFiles()?.map { it.name to it.isDirectory }
            } ?: return
            val directoriesOnly = target == Target.REMOTE_DIRECTORY || target == Target.LOCAL_DIRECTORY
            candidates = entries.filter { (name, directory) ->
                name.startsWith(prefix) && (prefix.startsWith(".") || !name.startsWith(".")) && (directory || !directoriesOnly)
            }.sortedBy { it.first.lowercase() }
        }
        if (candidates.isEmpty()) return
        val typed = word.substring(directoryPart.length)
        val common = candidates.map { it.first }.reduce { a, b -> a.commonPrefixWith(b) }
        if (candidates.size > 1 && common.length == typed.length) {
            emit("\r\n" + candidates.joinToString("  ") { (name, directory) -> printable(name) + if (directory) "/" else "" } + "\r\n")
            redraw()
            return
        }
        val unique = candidates.singleOrNull()
        val opening = raw.firstOrNull()?.takeIf { it == '"' || it == '\'' }
        val name = directoryPart + common
        val body = if (opening != null) name else name.replace(Regex("[\\s\\\\\"']")) { "\\" + it.value }
        val suffix = when {
            unique == null -> ""
            unique.second -> "/"
            opening != null -> "$opening "
            else -> " "
        }
        val inserted = (opening?.toString() ?: "") + body + suffix
        line = line.substring(0, start) + inserted + line.substring(cursor)
        cursor = start + inserted.length
        redraw()
    }

    private fun replaceLine(value: String) { line = value; cursor = value.length; redraw() }

    private fun redraw() = emit("\r\u001b[2K$prompt$line" + if (cursor < line.length) "\u001b[${line.length - cursor}D" else "")

    private suspend fun submit() {
        val text = line
        line = ""
        cursor = 0
        emit("\r\n")
        if (text.isNotBlank()) {
            if (history.lastOrNull() != text) history += text
            historyIndex = history.size
            abortRequested = false
            try {
                execute(tokenize(text))
            } catch (error: TransferAborted) {
                say("Transfer interrupted.")
            } catch (error: Exception) {
                say("Error: ${error.message}")
            }
        }
        if (!exited) emit(prompt)
    }

    private fun exit() { exited = true; onExit() }
    private fun say(text: String) = emit(text.replace("\n", "\r\n") + "\r\n")

    private suspend fun execute(args: List<String>) {
        if (args.isEmpty()) return
        val rest = args.drop(1)
        when (args[0].lowercase()) {
            "bye", "exit", "quit" -> exit()
            "help", "?" -> help()
            "pwd" -> say("Remote working directory: " + if (remoteCwd == ".") "(login directory)" else remoteCwd)
            "lpwd" -> say("Local working directory: ${localCwd.path}")
            "cd" -> cd(rest.firstOrNull())
            "lcd" -> lcd(rest.firstOrNull())
            "ls", "dir" -> ls(rest)
            "lls" -> lls(rest)
            "get", "mget" -> get(rest)
            "put", "mput" -> put(rest)
            "mkdir" -> single(rest, "mkdir") { path -> session.createDirectory(resolveRemote(path)).orFail("Couldn't create directory") }
            "rmdir" -> single(rest, "rmdir") { path -> session.delete(resolveRemote(path), true).orFail("Couldn't remove directory") }
            "rm", "delete" -> rm(rest)
            "rename", "mv" -> if (rest.size == 2) session.rename(resolveRemote(rest[0]), resolveRemote(rest[1])).orFail("Couldn't rename") else say("usage: rename old new")
            "chmod" -> chmod(rest)
            else -> say("Invalid command. Type help for the list of commands.")
        }
    }

    private fun help() = say(
        listOf(
            "Available commands (wildcards * ? [..] work in remote and local names):",
            "  ls [-la] [path]      List a remote directory (-l long format, -a include dotfiles)",
            "  cd [path]            Change remote directory (no argument: login directory)",
            "  pwd                  Show the remote working directory",
            "  get [-r] remote... [local]   Download files (-r: directories too)",
            "  put [-r] local... [remote]   Upload files (-r: directories too)",
            "  mkdir path           Create a remote directory",
            "  rmdir path           Remove an empty remote directory",
            "  rm [-r] path...      Delete remote files (-r: directories and their contents)",
            "  rename old new       Rename or move a remote item",
            "  chmod mode path      Set permissions, for example chmod 644 file",
            "  lls [path]           List a local directory",
            "  lcd [path]           Change local directory",
            "  lpwd                 Show the local working directory",
            "  help                 Show this help",
            "  bye                  Disconnect (also: exit, quit, Ctrl+D)",
            "Tab completes commands and remote or local names. Quote names that contain spaces. Ctrl+C interrupts a transfer."
        ).joinToString("\n")
    )

    private inline fun single(args: List<String>, name: String, action: (String) -> Unit) {
        if (args.isEmpty()) say("usage: $name path") else action(args[0])
    }

    private suspend fun cd(argument: String?) {
        if (argument.isNullOrBlank()) { remoteCwd = loginDirectory; return }
        val target = resolveRemote(argument)
        session.list(target).onSuccess { remoteCwd = target }.orFail("Couldn't change directory")
    }

    private fun lcd(argument: String?) {
        val target = resolveLocal(argument ?: "~")
        if (target.isDirectory) localCwd = target else say("Couldn't change local directory: ${target.path} is not a directory.")
    }

    private suspend fun ls(args: List<String>) {
        val flags = args.filter { it.startsWith("-") }.joinToString("")
        val path = resolveRemote(args.firstOrNull { !it.startsWith("-") } ?: "")
        val name = path.substringAfterLast('/')
        val entries = if (hasWildcard(name)) {
            val pattern = globToRegex(name)
            session.list(parentOf(path)).getOrElse { say("Couldn't list directory: ${it.message}"); return }.filter { pattern.matches(it.name) }
        } else {
            session.list(path).getOrElse { say("Couldn't list directory: ${it.message}"); return }
        }
        val shown = entries.filter { 'a' in flags || !it.name.startsWith(".") || hasWildcard(name) && name.startsWith(".") }.sortedBy { it.name.lowercase() }
        if ('l' in flags) shown.forEach { say(longListing(it)) } else shown.forEach { say(printable(it.name)) }
    }

    private fun lls(args: List<String>) {
        val showAll = args.any { it.startsWith("-") && 'a' in it }
        val directory = resolveLocal(args.firstOrNull { !it.startsWith("-") } ?: ".")
        val files = directory.listFiles()?.sortedBy { it.name.lowercase() } ?: return say("Couldn't list ${directory.path}.")
        files.filter { showAll || !it.name.startsWith(".") }.forEach { say(printable(it.name) + if (it.isDirectory) "/" else "") }
    }

    private suspend fun get(args: List<String>) {
        val recursive = args.any { it == "-r" || it == "-R" }
        val words = args.filter { !it.startsWith("-") || it.length == 1 }
        if (words.isEmpty()) return say("usage: get [-r] remote... [local]")
        val local = if (words.size > 1) words.last() else null
        val remotes = expandRemote(words.dropLast(if (local != null) 1 else 0))
        val destination = local?.let(::resolveLocal)
        if (destination != null && remotes.size > 1) destination.mkdirs()
        for (remote in remotes) {
            val name = remote.substringAfterLast('/')
            if (!safeLocalName(name)) { say("Skipping unsafe name ${printable(name)}"); continue }
            val target = when {
                destination == null -> File(localCwd, name)
                destination.isDirectory || remotes.size > 1 -> File(destination, name)
                else -> destination
            }
            when {
                recursive && isRemoteDirectory(remote) -> downloadDirectory(remote, target)
                else -> downloadFile(remote, target)
            }
        }
    }

    private suspend fun downloadFile(remote: String, target: File) {
        say("Fetching $remote to ${target.path}")
        var total = 0L
        // An existing local file is only replaced once the download succeeded.
        val destination = if (target.isFile) File.createTempFile(".kaiterm-", ".tmp", target.absoluteFile.parentFile) else target
        val result = destination.outputStream().buffered().use { out ->
            session.download(remote) { buffer, length ->
                if (abortRequested) throw TransferAborted()
                out.write(buffer, 0, length)
                total += length
            }
        }
        result.onSuccess {
            if (destination != target) Files.move(destination.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            say("Downloaded ${humanSize(total)}.")
        }.onFailure { error ->
            destination.delete()
            if (error is TransferAborted) throw error else say("Couldn't download $remote: ${error.message}")
        }
    }

    /** A remote entry name is server-supplied, so one that could leave the local target directory is refused. */
    private fun safeLocalName(name: String) = name != "." && name != ".." && '/' !in name && '\\' !in name

    private suspend fun downloadDirectory(remote: String, target: File) {
        target.mkdirs()
        val entries = session.list(remote).getOrElse { say("Couldn't list $remote: ${it.message}"); return }
        for (entry in entries.sortedBy { it.name.lowercase() }) {
            if (!safeLocalName(entry.name)) { say("Skipping unsafe name ${printable(entry.name)}"); continue }
            val child = joinRemote(remote, entry.name)
            if (entry.directory) downloadDirectory(child, File(target, entry.name)) else downloadFile(child, File(target, entry.name))
        }
    }

    private suspend fun put(args: List<String>) {
        val recursive = args.any { it == "-r" || it == "-R" }
        val words = args.filter { !it.startsWith("-") || it.length == 1 }
        if (words.isEmpty()) return say("usage: put [-r] local... [remote]")
        val remote = if (words.size > 1) words.last() else null
        val locals = expandLocal(words.dropLast(if (remote != null) 1 else 0))
        for (local in locals) {
            var target = resolveRemote(remote ?: local.name)
            if (remote != null && (locals.size > 1 || isRemoteDirectory(target))) target = joinRemote(target, local.name)
            when {
                local.isDirectory && recursive -> uploadDirectory(local, target)
                local.isDirectory -> say("${local.path} is a directory (use put -r).")
                else -> uploadFile(local, target)
            }
        }
    }

    private suspend fun uploadFile(local: File, remote: String) {
        say("Uploading ${local.path} to $remote")
        val result = local.inputStream().buffered().use { input ->
            session.upload(remote) { buffer ->
                if (abortRequested) throw TransferAborted()
                input.read(buffer)
            }
        }
        result.onSuccess { say("Uploaded ${humanSize(local.length())}.") }.onFailure { error ->
            if (error is TransferAborted) {
                runCatching { session.delete(remote, false) }
                throw error
            }
            say("Couldn't upload to $remote: ${error.message}")
        }
    }

    private suspend fun uploadDirectory(local: File, remote: String) {
        if (!isRemoteDirectory(remote)) session.createDirectory(remote).onFailure { say("Couldn't create $remote: ${it.message}"); return }
        for (child in local.listFiles().orEmpty().sortedBy { it.name.lowercase() }) {
            val target = joinRemote(remote, child.name)
            if (child.isDirectory) uploadDirectory(child, target) else uploadFile(child, target)
        }
    }

    private suspend fun rm(args: List<String>) {
        val recursive = args.any { it == "-r" || it == "-R" }
        val words = args.filter { !it.startsWith("-") || it.length == 1 }
        if (words.isEmpty()) return say("usage: rm [-r] path...")
        for (path in expandRemote(words)) {
            if (recursive && isRemoteDirectory(path)) deleteTree(path) else session.delete(path, false).orFail("Couldn't delete $path")
        }
    }

    private suspend fun deleteTree(directory: String) {
        val entries = session.list(directory).getOrElse { say("Couldn't list $directory: ${it.message}"); return }
        for (entry in entries) {
            val child = joinRemote(directory, entry.name)
            if (entry.directory) deleteTree(child) else session.delete(child, false).orFail("Couldn't delete $child")
        }
        session.delete(directory, true).orFail("Couldn't remove $directory")
    }

    private suspend fun chmod(args: List<String>) {
        val mode = args.firstOrNull()
        if (args.size != 2 || mode == null || !Regex("[0-7]{3,4}").matches(mode)) return say("usage: chmod mode path (mode in octal, for example 644)")
        session.setPermissions(resolveRemote(args[1]), mode.toInt(8)).orFail("Couldn't change permissions")
    }

    private fun Result<*>.orFail(prefix: String) { exceptionOrNull()?.let { say("$prefix: ${it.message}") } }

    private fun resolveRemote(argument: String): String {
        if (argument.isBlank()) return remoteCwd
        val path = when {
            argument == "~" -> loginDirectory
            argument.startsWith("~/") -> "$loginDirectory/${argument.drop(2)}"
            else -> argument
        }
        return normalizeRemote(if (path.startsWith("/")) path else if (remoteCwd == ".") path else "$remoteCwd/$path")
    }

    /** Expands wildcards in the last path segment against the server's directory listing; a name without one is taken as is. */
    private suspend fun expandRemote(arguments: List<String>): List<String> = arguments.flatMap { argument ->
        val path = resolveRemote(argument)
        val name = path.substringAfterLast('/')
        if (!hasWildcard(name)) return@flatMap listOf(path)
        val parent = parentOf(path)
        val pattern = globToRegex(name)
        val matches = session.list(parent).getOrElse { throw IllegalStateException("Couldn't list $parent: ${it.message}") }
            .filter { pattern.matches(it.name) && (name.startsWith(".") || !it.name.startsWith(".")) }
            .sortedBy { it.name.lowercase() }
        if (matches.isEmpty()) throw IllegalStateException("$argument: no match")
        matches.map { joinRemote(parent, it.name) }
    }

    private suspend fun isRemoteDirectory(path: String): Boolean {
        if (path == "/" || path == ".") return true
        val name = path.substringAfterLast('/')
        return session.list(parentOf(path)).getOrNull()?.firstOrNull { it.name == name }?.directory == true
    }

    private fun parentOf(path: String): String {
        val parent = path.substringBeforeLast('/', "")
        return when {
            parent.isNotEmpty() -> parent
            path.startsWith("/") -> "/"
            else -> "."
        }
    }

    private fun joinRemote(directory: String, name: String) = when (directory) {
        "/" -> "/$name"
        "." -> name
        else -> "${directory.trimEnd('/')}/$name"
    }

    private fun resolveLocal(argument: String): File {
        val home = File(System.getProperty("user.home"))
        val file = when {
            argument == "~" -> home
            argument.startsWith("~/") -> File(home, argument.drop(2))
            else -> File(argument).let { if (it.isAbsolute) it else File(localCwd, argument) }
        }
        return runCatching { file.canonicalFile }.getOrDefault(file)
    }

    private fun expandLocal(arguments: List<String>): List<File> = arguments.flatMap { argument ->
        val file = resolveLocal(argument)
        if (!hasWildcard(file.name)) return@flatMap listOf(file.also { if (!it.exists()) throw IllegalStateException("${it.path}: no such file or directory") })
        val pattern = globToRegex(file.name)
        val matches = file.parentFile?.listFiles().orEmpty().filter { pattern.matches(it.name) && (file.name.startsWith(".") || !it.name.startsWith(".")) }
            .sortedBy { it.name.lowercase() }
        if (matches.isEmpty()) throw IllegalStateException("$argument: no match")
        matches
    }

    private fun longListing(entry: RemoteFileEntry): String {
        val permissions = entry.permissions.ifBlank { if (entry.directory) "d---------" else "----------" }
        val modified = if (entry.modifiedSeconds > 0) SimpleDateFormat("MMM dd HH:mm", Locale.ENGLISH).format(Date(entry.modifiedSeconds * 1000)) else "-".padEnd(12)
        return "%-10s %10d %s %s".format(permissions, entry.size, modified, printable(entry.name))
    }

    // Names come from the server: never let one inject terminal escape sequences.
    private fun printable(name: String) = name.map { if (it < ' ' || it == '\u007f') '?' else it }.joinToString("")
}

/** Splits a command line into words; single or double quotes group words and a backslash escapes the next character. */
internal fun tokenize(text: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var inToken = false
    var quote: Char? = null
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '\\' && i + 1 < text.length && quote != '\'' -> { current.append(text[++i]); inToken = true }
            quote != null -> if (c == quote) quote = null else current.append(c)
            c == '"' || c == '\'' -> { quote = c; inToken = true }
            c.isWhitespace() -> if (inToken) { tokens += current.toString(); current.clear(); inToken = false }
            else -> { current.append(c); inToken = true }
        }
        i++
    }
    if (inToken) tokens += current.toString()
    return tokens
}

/** Collapses `.` and `..` in a remote path; a relative path keeps leading `..` (they resolve against the login directory). */
internal fun normalizeRemote(path: String): String {
    val absolute = path.startsWith("/")
    val stack = ArrayDeque<String>()
    for (segment in path.split('/')) {
        when {
            segment.isEmpty() || segment == "." -> Unit
            segment == ".." -> if (stack.isNotEmpty() && stack.last() != "..") stack.removeLast() else if (!absolute) stack.addLast("..")
            else -> stack.addLast(segment)
        }
    }
    val joined = stack.joinToString("/")
    return if (absolute) "/$joined" else joined.ifEmpty { "." }
}

internal fun hasWildcard(name: String) = name.any { it == '*' || it == '?' || it == '[' }

/** A shell glob (`*`, `?`, `[abc]`, `[!a-z]`) as a regex matching one whole name. */
internal fun globToRegex(pattern: String): Regex {
    val out = StringBuilder()
    var i = 0
    while (i < pattern.length) {
        val c = pattern[i]
        when (c) {
            '*' -> out.append("[^/]*")
            '?' -> out.append("[^/]")
            '[' -> {
                val end = pattern.indexOf(']', i + 2)
                if (end < 0) out.append("\\[") else {
                    var body = pattern.substring(i + 1, end)
                    val negate = body.startsWith("!") || body.startsWith("^")
                    if (negate) body = body.drop(1)
                    out.append(if (negate) "[^" else "[").append(body.replace("\\", "\\\\").replace("[", "\\[")).append(']')
                    i = end
                }
            }
            else -> out.append(Regex.escape(c.toString()))
        }
        i++
    }
    return Regex(out.toString())
}

private fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes bytes"
    bytes < 1024 * 1024 -> "%.1f KB".format(Locale.ROOT, bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.ROOT, bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(Locale.ROOT, bytes / (1024.0 * 1024 * 1024))
}
