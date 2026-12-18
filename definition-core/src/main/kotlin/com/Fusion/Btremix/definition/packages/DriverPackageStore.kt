package com.Fusion.Btremix.definition.packages

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persists installed `.drpkg` files inside an app-private directory (`driver-packages/`).
 */
class DriverPackageStore(private val directory: File) {

    fun directory(): File = directory

    fun packageFile(driverId: String): File = File(directory, "$driverId.$PACKAGE_EXTENSION")

    fun list(): List<File> {
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".$PACKAGE_EXTENSION", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun read(file: File): ByteArray = try {
        file.readBytes()
    } catch (error: IOException) {
        throw PackageException(PackageError.StorageFailure("cannot read '${file.name}': ${error.message}"))
    }

    fun exists(driverId: String): Boolean = packageFile(driverId).isFile

    fun write(driverId: String, bytes: ByteArray): File {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw PackageException(PackageError.StorageFailure("cannot create '${directory.path}'"))
            }
            val target = packageFile(driverId)
            val temporary = File(directory, ".${driverId}.${System.nanoTime()}.tmp")
            temporary.writeBytes(bytes)
            moveReplacing(temporary, target)
            return target
        } catch (error: PackageException) {
            throw error
        } catch (error: IOException) {
            throw PackageException(PackageError.StorageFailure("cannot persist '$driverId': ${error.message}"))
        }
    }

    fun delete(driverId: String): Boolean = try {
        val file = packageFile(driverId)
        !file.exists() || file.delete()
    } catch (error: SecurityException) {
        throw PackageException(PackageError.StorageFailure("cannot delete '$driverId': ${error.message}"))
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val PACKAGE_EXTENSION: String = "drpkg"
        const val DIRECTORY_NAME: String = "driver-packages"
    }
}
