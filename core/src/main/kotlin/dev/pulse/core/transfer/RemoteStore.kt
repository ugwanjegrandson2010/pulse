package dev.pulse.core.transfer

import java.nio.file.Files
import java.nio.file.Path

data class RemoteObject(val name: String, val bytes: Long)

/** Option C talks to storage the user already owns; Pulse never runs a server. */
interface RemoteStore {
    val description: String
    fun list(prefix: String): List<RemoteObject>
    fun put(name: String, bytes: ByteArray): Boolean
    fun get(name: String): ByteArray?
}

/** Option B/C on a mounted volume or synced folder. */
class FolderRemote(private val root: Path) : RemoteStore {
    override val description: String get() = "Folder ${root.toAbsolutePath()}"

    override fun list(prefix: String): List<RemoteObject> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { root.relativize(it).toString().replace('\\', '/') }
                .filter { it.startsWith(prefix) }
                .map { RemoteObject(it, Files.size(root.resolve(it))) }
                .toList()
        }
    }

    override fun put(name: String, bytes: ByteArray): Boolean {
        val target = root.resolve(name).normalize()
        require(target.startsWith(root.normalize())) { "path escapes remote root" }
        Files.createDirectories(target.parent)
        val tmp = target.resolveSibling(target.fileName.toString() + ".part")
        Files.write(tmp, bytes)
        try {
            Files.move(
                tmp, target,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        return true
    }

    override fun get(name: String): ByteArray? {
        val target = root.resolve(name).normalize()
        if (!target.startsWith(root.normalize()) || !Files.isRegularFile(target)) return null
        return Files.readAllBytes(target)
    }
}
