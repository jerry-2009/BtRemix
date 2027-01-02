package com.Fusion.Btremix.melody.bridge

import android.os.ParcelFileDescriptor
import com.Fusion.Btremix.definition.session.DefinitionBoundSession
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.config.MelodySupportRegistry
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Shared FD-backed icon provider for `IMelodyTransport.openIcon` and `MelodyStatePublisher` revisions.
 *
 * Computes a deterministic 64-bit revision hash per `(mac, packageId, packageVersion)` so the host
 * only pulls the PNG pipe when the package or icon actually changes.
 */
internal class MelodyIconFdProvider(
    private val sessions: SessionRegistry,
    private val registry: MelodySupportRegistry,
    private val iconBytes: (mac: String, packageId: String) -> ByteArray?,
    private val scope: CoroutineScope,
    private val log: MelodyBridgeLog,
) {
    private data class CachedRevision(
        val packageId: String,
        val packageVersion: String,
        val revision: Long,
    )

    private val revisions = ConcurrentHashMap<String, CachedRevision>()

    /** Returns a deterministic non-zero revision when [mac] has a valid PNG icon, or `0L` otherwise. */
    fun iconRevision(mac: String): Long {
        val key = MelodyMac.normalize(mac)
        val (packageId, packageVersion) = resolvePackage(key) ?: run {
            revisions.remove(key)
            return 0L
        }
        revisions[key]?.let { cached ->
            if (cached.packageId == packageId && cached.packageVersion == packageVersion) {
                return cached.revision
            }
        }
        val bytes = readValidIcon(key, packageId)
        val rev = if (bytes == null) 0L else computeRevision(packageId, packageVersion, bytes)
        revisions[key] = CachedRevision(packageId, packageVersion, rev)
        return rev
    }

    /** Opens a read-only pipe streaming [mac]'s validated `assets/icon.png`, or `null` if unavailable. */
    fun openIcon(mac: String): ParcelFileDescriptor? {
        val key = MelodyMac.normalize(mac)
        val (packageId, _) = resolvePackage(key) ?: return null
        val bytes = readValidIcon(key, packageId) ?: return null
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrElse {
            log.warn("melody.transport.icon_pipe_failed", it)
            return null
        }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        scope.launch(Dispatchers.IO) {
            runCatching {
                FileOutputStream(writeEnd.fileDescriptor).use { out ->
                    out.write(bytes)
                }
            }.onFailure {
                log.warn("melody.transport.icon_write_failed", it)
            }.also {
                runCatching { writeEnd.close() }
            }
        }
        log.event("melody.transport.open_icon", "mac" to key, "bytes" to bytes.size)
        return readEnd
    }

    private fun resolvePackage(key: String): Pair<String, String>? {
        registry.support(key)?.let { device ->
            return device.packageId to device.packageVersion
        }
        val sessionDef = (sessions.find(key) as? DefinitionBoundSession)?.definition ?: return null
        return sessionDef.manifest.id to sessionDef.manifest.version
    }

    private fun readValidIcon(key: String, packageId: String): ByteArray? {
        val bytes = runCatching { iconBytes(key, packageId) }.getOrNull() ?: return null
        if (bytes.isEmpty() || !MelodyArtworkContract.isValidPng(bytes)) return null
        return bytes
    }

    private fun computeRevision(packageId: String, packageVersion: String, bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(packageId.toByteArray(Charsets.UTF_8))
        crc.update(0)
        crc.update(packageVersion.toByteArray(Charsets.UTF_8))
        crc.update(0)
        crc.update(bytes)
        val raw = crc.value or (bytes.size.toLong() shl 32)
        return if (raw == 0L) 1L else raw
    }
}
