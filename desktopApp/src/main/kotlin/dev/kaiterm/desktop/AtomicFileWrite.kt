package dev.kaiterm.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

internal val privateFilePermissions = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
internal val privateDirectoryPermissions =
    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)

private val jsonWriter = Json { prettyPrint = true }

internal fun setFilePermissions(path: Path, permissions: Set<PosixFilePermission>) {
    runCatching { Files.setPosixFilePermissions(path, permissions) }
}

// Writes `value` to `path` via a same-directory temp file + atomic rename (falling back to a plain
// overwrite move if the filesystem doesn't support atomic rename), so a reader never observes a partially
// written file. `filePermissions` is applied to the temp file before the rename and to the final path
// after; pass null to leave the destination's own permissions alone (e.g. a non-secret cache file).
internal fun writeJsonAtomically(path: Path, value: JsonObject, directoryPermissions: Set<PosixFilePermission>, filePermissions: Set<PosixFilePermission>?) {
    Files.createDirectories(path.parent)
    setFilePermissions(path.parent, directoryPermissions)
    val temporary = path.resolveSibling("${path.fileName}.tmp")
    Files.writeString(temporary, jsonWriter.encodeToString(JsonObject.serializer(), value) + "\n")
    filePermissions?.let { setFilePermissions(temporary, it) }
    runCatching { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        .getOrElse { Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING) }
    filePermissions?.let { setFilePermissions(path, it) }
}
