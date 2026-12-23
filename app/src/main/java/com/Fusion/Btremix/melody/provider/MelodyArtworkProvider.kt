package com.Fusion.Btremix.melody.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.definition.session.DefinitionBoundSession
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import com.Fusion.Btremix.melody.bridge.MelodyBridgeLog
import java.io.FileNotFoundException
import java.io.FileOutputStream

/**
 * Read-only exported `ContentProvider` serving managed device `assets/icon.png` bytes over a pipe
 * to allow-listed ColorOS callers (Phase D).
 */
class MelodyArtworkProvider : ContentProvider() {

    private val log by lazy { MelodyBridgeLog() }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? =
        if (MelodyArtworkContract.parseDeviceMac(uri.pathSegments) != null) {
            MelodyArtworkContract.MIME_PNG
        } else {
            null
        }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = throw UnsupportedOperationException("Read-only artwork provider")

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read-only artwork provider")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Read-only artwork provider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only artwork provider")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") {
            throw SecurityException("Read-only mode required")
        }
        val ctx = context ?: throw FileNotFoundException("No provider context")
        enforceCallerAllowed(ctx.packageManager)

        val mac = MelodyArtworkContract.parseDeviceMac(uri.pathSegments)
            ?: throw FileNotFoundException("Invalid artwork URI")
        val app = ctx.applicationContext as? BtRemixApplication
            ?: throw FileNotFoundException("Application unavailable")

        if (app.overrides.state.value[mac]?.mode == com.Fusion.Btremix.device.registry.OverrideMode.EXCLUDED) {
            throw FileNotFoundException("Unmanaged device")
        }
        val packageId = app.melodySupport.support(mac)?.definition?.manifest?.id
            ?: (app.sessions.find(mac) as? DefinitionBoundSession)?.definition?.manifest?.id
            ?: throw FileNotFoundException("Unmanaged device")
        val bytes = app.artwork.iconBytes(mac, packageId)
        if (!MelodyArtworkContract.isValidPng(bytes) || bytes == null) {
            throw FileNotFoundException("Artwork unavailable or invalid")
        }

        return openPipeHelper(
            uri,
            MelodyArtworkContract.MIME_PNG,
            null,
            bytes,
        ) { output, _, _, _, data ->
            FileOutputStream(output.fileDescriptor).use { it.write(data) }
        }
    }

    private fun enforceCallerAllowed(pm: android.content.pm.PackageManager) {
        val callingUid = Binder.getCallingUid()
        if (callingUid == Process.myUid() || callingUid < Process.FIRST_APPLICATION_UID) return
        val packages = runCatching { pm.getPackagesForUid(callingUid) }.getOrNull().orEmpty()
        if (packages.any { it in MelodyArtworkContract.ALLOWED_CALLER_PACKAGES }) return
        log.event(
            "melody.artwork.denied",
            "uid" to callingUid,
            "packages" to packages.joinToString(","),
        )
        throw SecurityException("Caller not allow-listed for artwork")
    }
}
