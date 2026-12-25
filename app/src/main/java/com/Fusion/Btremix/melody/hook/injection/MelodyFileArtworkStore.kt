package com.Fusion.Btremix.melody.hook.injection

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import com.Fusion.Btremix.melody.api.MelodyFileArtworkPolicy
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import java.io.File
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Shared host-side cache/exporter that materializes a managed device's `assets/icon.png` inside
 * `com.oplus.melody`'s own `files/android_asset_export/` directory so `com.oplus.melody.fileProvider`
 * can serve and `grantUriPermission` it to Device Center, Launcher, Assistant Screen, and SystemUI.
 *
 * The synchronous lookups (`cachedUriFast`, `cachedUriOrWarm`) never block on Binder IPC; when the
 * file is missing or not yet refreshed in this process, export runs on a dedicated daemon thread and
 * invokes the caller's callback to update `DeviceInfo.iconUrl` and notify Device Center.
 */
internal object MelodyFileArtworkStore {

    private val uriByMac = ConcurrentHashMap<String, String>()
    private val fileByMac = ConcurrentHashMap<String, File>()
    private val controlDirByMac = ConcurrentHashMap<String, File>()
    private val inflight = ConcurrentHashMap<String, CompletableFuture<String?>>()
    private val refreshedThisProcess: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    private val exportExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BtRemixMelodyArtworkExport").apply { isDaemon = true }
    }

    /** Zero-IPC lookup of an already exported PNG file on disk. */
    fun cachedFileFast(context: Context, mac: String): File? {
        val key = MelodyMac.normalize(mac)
        val cachedFile = fileByMac[key]
        if (cachedFile != null && cachedFile.isFile && cachedFile.length() > 0L) {
            return cachedFile
        }
        if (cachedFile != null && !cachedFile.exists()) {
            fileByMac.remove(key)
            uriByMac.remove(key)
        }
        val exportDir = File(context.filesDir, MelodyFileArtworkPolicy.EXPORT_SUBDIR)
        val existing = runCatching {
            exportDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L && MelodyFileArtworkPolicy.isManagedExportFileName(it.name, key) }
                ?.maxByOrNull { it.lastModified() }
        }.getOrNull() ?: return null
        fileByMac[key] = existing
        return existing
    }

    /** Zero-IPC lookup of an already materialized synthetic `ControlSourceDO` resource directory. */
    fun cachedControlDirFast(context: Context, mac: String): File? {
        val key = MelodyMac.normalize(mac)
        val cachedDir = controlDirByMac[key]
        if (isValidControlDir(cachedDir)) {
            return cachedDir
        }
        if (cachedDir != null) {
            controlDirByMac.remove(key)
        }
        val exportDir = File(context.filesDir, MelodyFileArtworkPolicy.EXPORT_SUBDIR)
        val existing = runCatching {
            exportDir.listFiles()
                ?.filter {
                    it.isDirectory &&
                        MelodyFileArtworkPolicy.isManagedControlDirName(it.name, key) &&
                        isValidControlDir(it)
                }
                ?.maxByOrNull { it.lastModified() }
        }.getOrNull() ?: return null
        controlDirByMac[key] = existing
        return existing
    }

    /** Zero-IPC lookup of an already exported PNG file and its host `FileProvider` URI. */
    fun cachedUriFast(context: Context, mac: String, loader: ClassLoader): String? {
        val key = MelodyMac.normalize(mac)
        val existing = cachedFileFast(context, key) ?: return null
        val cachedUri = uriByMac[key]
        if (cachedUri != null) {
            return cachedUri
        }
        val uri = resolveFileProviderUri(context, existing, loader)
        uriByMac[key] = uri
        return uri
    }

    /**
     * Returns the cached `FileProvider` URI immediately without blocking, and triggers a single
     * background refresh per MAC per process so updated `.dcpkg` icons replace stale files on disk.
     */
    fun cachedUriOrWarm(
        context: Context,
        mac: String,
        loader: ClassLoader,
        log: MelodyLog,
        onExported: ((String, String) -> Unit)? = null,
    ): String? {
        val key = MelodyMac.normalize(mac)
        if (refreshedThisProcess.add(key)) {
            exportAsync(context, key, loader, log, onExported)
        }
        return cachedUriFast(context, key, loader)
    }

    /** Fetches, validates, atomically writes, grants, and caches `assets/icon.png` for [mac]. */
    fun exportAsync(
        context: Context,
        mac: String,
        loader: ClassLoader,
        log: MelodyLog,
        onExported: ((String, String) -> Unit)? = null,
    ): CompletableFuture<String?> {
        val key = MelodyMac.normalize(mac)
        val existing = inflight[key]
        if (existing != null) return existing

        val appCtx = context.applicationContext ?: context
        val future = CompletableFuture<String?>()
        val winner = inflight.putIfAbsent(key, future)
        if (winner != null) return winner

        exportExecutor.execute {
            try {
                val uri = exportBlocking(appCtx, key, loader, log)
                future.complete(uri)
                if (uri != null) {
                    runCatching { onExported?.invoke(key, uri) }
                        .onFailure { log.warn("melody.artwork.export_callback_failed", it) }
                }
            } catch (error: Throwable) {
                log.warn("melody.artwork.export_failed", error)
                future.complete(null)
            } finally {
                inflight.remove(key, future)
            }
        }
        return future
    }

    /** Async export returning the local PNG [File] for [DetailSourceDTO.picFilePath]. */
    fun exportFileAsync(
        context: Context,
        mac: String,
        loader: ClassLoader,
        log: MelodyLog,
    ): CompletableFuture<File?> {
        val key = MelodyMac.normalize(mac)
        val appCtx = context.applicationContext ?: context
        return exportAsync(appCtx, key, loader, log)
            .thenApplyAsync({ cachedFileFast(appCtx, key) }, exportExecutor)
    }

    /** Async export returning the synthetic `ControlSourceDO` resource directory for [DownloadRepository]. */
    fun exportControlDirAsync(
        context: Context,
        mac: String,
        loader: ClassLoader,
        log: MelodyLog,
    ): CompletableFuture<File?> {
        val key = MelodyMac.normalize(mac)
        val appCtx = context.applicationContext ?: context
        return exportAsync(appCtx, key, loader, log).thenApplyAsync({
            cachedControlDirFast(appCtx, key)?.let { return@thenApplyAsync it }
            val existingFile = cachedFileFast(appCtx, key) ?: return@thenApplyAsync null
            val bytes = runCatching { existingFile.readBytes() }.getOrNull() ?: return@thenApplyAsync null
            if (bytes.isEmpty()) return@thenApplyAsync null
            val hash8 = MelodyFileArtworkPolicy.hash8OfManagedExportFileName(existingFile.name, key)
                ?: MelodyFileArtworkPolicy.sha256Hex8(bytes)
            val exportDir = File(appCtx.filesDir, MelodyFileArtworkPolicy.EXPORT_SUBDIR)
            materializeControlDir(exportDir, key, hash8, bytes)
        }, exportExecutor)
    }

    private fun exportBlocking(
        context: Context,
        key: String,
        loader: ClassLoader,
        log: MelodyLog,
    ): String? {
        val client = runCatching { MelodyBridgeClients.getOrCreate(context, log) }.getOrNull() ?: return null
        if (client.managedMacsFast().none { MelodyMac.normalize(it) == key }) return null
        if (!client.hasIconFast(key)) return null

        val bytes = runCatching { client.icon(key) }.getOrNull() ?: return null
        if (!MelodyArtworkContract.isValidPng(bytes)) {
            log.event("melody.artwork.export_skipped", "mac" to key, "reason" to "invalid_png", "bytes" to bytes.size)
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!MelodyHeaderArtwork.isUsableIcon(bounds.outWidth, bounds.outHeight)) {
            log.event(
                "melody.artwork.export_skipped",
                "mac" to key,
                "reason" to "too_small",
                "size" to "${bounds.outWidth}x${bounds.outHeight}",
            )
            return null
        }

        val hash8 = MelodyFileArtworkPolicy.sha256Hex8(bytes)
        val targetName = MelodyFileArtworkPolicy.fileName(key, hash8)
        val exportDir = File(context.filesDir, MelodyFileArtworkPolicy.EXPORT_SUBDIR)
        if (!exportDir.exists() && !exportDir.mkdirs()) {
            log.event("melody.artwork.export_skipped", "mac" to key, "reason" to "mkdir_failed")
            return null
        }

        val targetFile = File(exportDir, targetName)
        if (!targetFile.exists() || targetFile.length() != bytes.size.toLong()) {
            val written = writeAtomically(targetFile, bytes)
            if (!written) {
                log.event("melody.artwork.export_skipped", "mac" to key, "reason" to "write_failed")
                return null
            }
            cleanupOldFiles(exportDir, key, targetName)
        }

        val uriStr = resolveFileProviderUri(context, targetFile, loader)
        fileByMac[key] = targetFile
        uriByMac[key] = uriStr
        materializeControlDir(exportDir, key, hash8, bytes)
        grantReadPermissions(context, uriStr)
        log.event(
            "melody.artwork.exported",
            "mac" to key,
            "file" to targetName,
            "bytes" to bytes.size,
        )
        return uriStr
    }

    private fun isValidControlDir(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        val configFile = File(dir, MelodyFileArtworkPolicy.CONTROL_CONFIG_FILE)
        val iconFile = File(dir, MelodyFileArtworkPolicy.CONTROL_ICON_FILE)
        return configFile.isFile && configFile.length() > 0L && iconFile.isFile && iconFile.length() > 0L
    }

    private fun materializeControlDir(exportDir: File, key: String, hash8: String, bytes: ByteArray): File? {
        val dirName = MelodyFileArtworkPolicy.controlDirName(key, hash8)
        val controlDir = File(exportDir, dirName)
        if (!controlDir.exists() && !controlDir.mkdirs()) return null
        val iconFile = File(controlDir, MelodyFileArtworkPolicy.CONTROL_ICON_FILE)
        if (!iconFile.isFile || iconFile.length() != bytes.size.toLong()) {
            if (!writeAtomically(iconFile, bytes)) return null
        }
        val configFile = File(controlDir, MelodyFileArtworkPolicy.CONTROL_CONFIG_FILE)
        val configBytes = MelodyFileArtworkPolicy.buildControlConfigJson().toByteArray(Charsets.UTF_8)
        if (!configFile.isFile || configFile.length() != configBytes.size.toLong()) {
            if (!writeAtomically(configFile, configBytes)) return null
        }
        if (!isValidControlDir(controlDir)) return null
        controlDirByMac[key] = controlDir
        cleanupOldControlDirs(exportDir, key, dirName)
        return controlDir
    }

    private fun cleanupOldControlDirs(exportDir: File, key: String, keepName: String) {
        runCatching {
            exportDir.listFiles()?.forEach { file ->
                if (file.isDirectory && file.name != keepName && MelodyFileArtworkPolicy.isManagedControlDirName(file.name, key)) {
                    file.deleteRecursively()
                }
            }
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val temp = File(target.parentFile, "${target.name}.tmp")
        val renamed = runCatching {
            temp.writeBytes(bytes)
            if (target.exists()) target.delete()
            temp.renameTo(target)
        }.getOrDefault(false)
        if (renamed && target.exists()) return true
        runCatching { temp.delete() }
        return runCatching {
            target.writeBytes(bytes)
            target.exists() && target.length() == bytes.size.toLong()
        }.getOrDefault(false)
    }

    private fun cleanupOldFiles(exportDir: File, key: String, keepName: String) {
        runCatching {
            exportDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name != keepName && MelodyFileArtworkPolicy.isManagedExportFileName(file.name, key)) {
                    file.delete()
                }
            }
        }
    }

    fun grantReadPermissions(context: Context, uriString: String, extraPackage: String? = null) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
        val targets = if (extraPackage.isNullOrBlank()) {
            MelodyFileArtworkPolicy.GRANT_PACKAGES
        } else {
            (MelodyFileArtworkPolicy.GRANT_PACKAGES + extraPackage).distinct()
        }
        for (pkg in targets) {
            runCatching {
                context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun resolveFileProviderUri(context: Context, file: File, loader: ClassLoader): String {
        val authority = "${context.packageName}${MelodyFileArtworkPolicy.FILE_PROVIDER_SUFFIX}"
        val fromHost = runCatching {
            val hostFp = Class.forName("androidx.core.content.FileProvider", false, loader)
            val method = hostFp.getMethod(
                "getUriForFile",
                Context::class.java,
                String::class.java,
                File::class.java,
            )
            (method.invoke(null, context, authority, file) as? Uri)?.toString()
        }.getOrNull()
        if (!fromHost.isNullOrBlank()) return fromHost

        val fromModule = runCatching {
            FileProvider.getUriForFile(context, authority, file).toString()
        }.getOrNull()
        if (!fromModule.isNullOrBlank()) return fromModule

        return MelodyFileArtworkPolicy.buildFallbackFileProviderUri(context.packageName, file.name)
    }
}
