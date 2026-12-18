package com.Fusion.Btremix.definition.packages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Abstraction over built-in `.drpkg` payloads shipped with the host application. */
interface BuiltInDriverSource {
    fun list(): List<String>
    fun read(name: String): ByteArray
}

/**
 * Loads built-in and installed `.drpkg` packages into [DriverPackageManager].
 *
 * Must run before [DevicePackageBootstrap.load] so external driver dependencies are already
 * registered when persisted device packages are validated.
 */
class DriverPackageBootstrap(
    val manager: DriverPackageManager,
    private val builtIns: BuiltInDriverSource? = null,
    private val reader: DriverPackageReader = DriverPackageReader(),
    private val validator: DriverPackageValidator = DriverPackageValidator(),
) {
    val registry: DriverPackageRegistry get() = manager.registry

    private val mutableReady = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = mutableReady.asStateFlow()

    private val mutableFailures = MutableStateFlow<List<PackageLoadFailure>>(emptyList())
    val failures: StateFlow<List<PackageLoadFailure>> = mutableFailures.asStateFlow()

    @Synchronized
    fun load(): List<PackageLoadFailure> {
        val failures = mutableListOf<PackageLoadFailure>()
        failures += registerBuiltIns()
        failures += manager.refreshInstalled().map { PackageLoadFailure(null, it) }
        mutableFailures.value = failures
        mutableReady.value = true
        return failures
    }

    fun loadIfNeeded() {
        if (!ready.value) load()
    }

    private fun registerBuiltIns(): List<PackageLoadFailure> {
        val source = builtIns ?: return emptyList()
        val failures = mutableListOf<PackageLoadFailure>()
        val packages = mutableListOf<DriverPackage>()
        source.list().forEach { name ->
            runCatching {
                val raw = reader.read(source.read(name), name)
                validator.validate(raw, DriverPackageSource.BUILT_IN)
            }
                .onSuccess(packages::add)
                .onFailure { failures += PackageLoadFailure(name, it.asPackageError(name)) }
        }
        failures += manager.registerBuiltIns(packages).map { PackageLoadFailure(null, it) }
        return failures
    }
}
