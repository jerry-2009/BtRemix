package com.Fusion.Btremix.definition.loader

/**
 * Supplies the Definition documents that ship inside the APK.
 *
 * The abstraction keeps [com.Fusion.Btremix.definition.packages.DevicePackageBootstrap] free of
 * Android so the boot sequence can be exercised from JVM tests.
 */
interface BuiltInDefinitionSource {
    /** Definition document names, in load order. */
    fun list(): List<String>

    /** Reads one document by the name returned from [list]. */
    fun read(name: String): String
}
