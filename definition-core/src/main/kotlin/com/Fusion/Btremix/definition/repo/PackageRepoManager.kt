package com.Fusion.Btremix.definition.repo

import com.Fusion.Btremix.definition.packages.DevicePackageRepository
import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.DriverPackageLimits
import com.Fusion.Btremix.definition.packages.DriverPackageRepository
import com.Fusion.Btremix.definition.packages.PackageLimits
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class PackageRepoManager(
    private val store: PackageRepoSourceStore,
    private val transport: RepoTransport,
    private val driverRepository: DriverPackageRepository,
    private val deviceRepository: DevicePackageRepository,
    private val allowCleartextHttp: Boolean = false,
) {
    private val configs = MutableStateFlow(store.read())
    private val states = MutableStateFlow(configs.value.map { RepoSourceSnapshot(it) })
    private val installs = Mutex()
    val sources = configs.asStateFlow()
    val snapshots = states.asStateFlow()

    // Changing enablement invalidates an in-flight refresh, including a disable/enable cycle.
    @Synchronized
    private fun syncSources() {
        configs.value = store.read()
        states.value = configs.value.map { source ->
            val previous = states.value.find { it.source.id == source.id }
            if (previous == null || previous.source.enabled != source.enabled) RepoSourceSnapshot(source)
            else if (previous.source == source) previous else previous.copy(source = source)
        }
    }

    suspend fun addCustomSource(rawUrl: String, customName: String? = null): RepoSourceConfig = withContext(Dispatchers.IO) {
        val source = store.addCustomSource(rawUrl, customName)
        syncSources()
        refreshSource(source.id)
        sources.value.find { it.id == source.id } ?: source
    }

    suspend fun setSourceEnabled(sourceId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        store.setSourceEnabled(sourceId, enabled)
        syncSources()
        if (enabled) refreshSource(sourceId)
    }

    suspend fun removeCustomSource(sourceId: String) = withContext(Dispatchers.IO) {
        store.removeCustomSource(sourceId)
        syncSources()
    }

    suspend fun refreshAll() = coroutineScope {
        sources.value.filter { it.enabled }.forEach { launch { refreshSource(it.id) } }
    }

    suspend fun refreshSource(sourceId: String) = withContext(Dispatchers.IO) {
        val pending = synchronized(this@PackageRepoManager) {
            val current = states.value.find { it.source.id == sourceId && it.source.enabled && !it.loading }
                ?: return@withContext
            current.copy(loading = true, error = null).also { replace(current, it) }
        }
        val source = pending.source
        try {
            val response = fetch(listOf(source.url) + source.fallbackUrls, RepoIndexCodec.MAX_BYTES)
            val json = try {
                response.bytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw RepoError.InvalidIndex("索引须为 UTF-8 文本")
            }
            val index = RepoIndexCodec.parse(json)
            currentCoroutineContext().ensureActive()
            synchronized(this@PackageRepoManager) {
                if (states.value.none { it === pending }) return@synchronized
                if (!source.isOfficial && source.name.isBlank()) {
                    store.updateName(sourceId, index.name)
                }
                replace(pending, RepoSourceSnapshot(source, index, response.effectiveUrl, fetchedAt = System.currentTimeMillis()))
                syncSources()
            }
        } catch (error: CancellationException) {
            replace(pending, pending.copy(loading = false))
            throw error
        } catch (error: Exception) {
            replace(pending, pending.copy(loading = false, error = error as? RepoError ?: RepoError.Network(error)))
        }
    }

    @Synchronized
    private fun replace(old: RepoSourceSnapshot, new: RepoSourceSnapshot) {
        states.value = states.value.map { if (it === old) new else it }
    }

    private suspend fun fetch(
        urls: List<String>,
        limit: Long,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): RepoResponse {
        var failure: RepoError? = null
        for (url in urls.distinct()) {
            currentCoroutineContext().ensureActive()
            RepoUrls.checked(url, allowCleartextHttp)
            try {
                val response = transport.fetchResponse(url, limit, onProgress)
                if (response.bytes.size > limit) throw RepoError.TooLarge(limit)
                return response
            } catch (error: IOException) {
                failure = RepoError.Network(error)
            } catch (error: RepoError) {
                if (error !is RepoError.Network && error !is RepoError.Http) throw error
                failure = error
            }
        }
        throw failure ?: RepoError.Unavailable()
    }

    private fun active(id: String) = snapshots.value.firstOrNull { it.source.enabled && it.source.id == id }
        ?: throw RepoError.Unavailable()

    private suspend fun download(
        snapshot: RepoSourceSnapshot,
        entry: RepoEntry,
        limit: Long,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): ByteArray {
        if (entry.sizeBytes > limit) throw RepoError.TooLarge(limit)
        val source = snapshot.source
        val bases = listOfNotNull(snapshot.effectiveIndexUrl, source.url) + source.fallbackUrls
        val urls = bases.map { RepoUrls.resolvePackageUrl(it, entry.url, allowCleartextHttp) }
        val progressAdapter = onProgress?.let { cb ->
            { downloaded: Long, reportedTotal: Long ->
                cb(downloaded, if (reportedTotal > 0L) reportedTotal else entry.sizeBytes)
            }
        }
        val bytes = fetch(urls, limit, progressAdapter).bytes
        onProgress?.invoke(bytes.size.toLong(), if (entry.sizeBytes > 0L) entry.sizeBytes else bytes.size.toLong())
        if (!entry.sha256.isNullOrEmpty() && RepoDigest.sha256Hex(bytes) != entry.sha256) {
            throw RepoError.DigestMismatch()
        }
        if (entry.sizeBytes != bytes.size.toLong()) throw RepoError.PackageMismatch()
        currentCoroutineContext().ensureActive()
        active(source.id)
        return bytes
    }

    suspend fun installDriver(
        sourceId: String,
        entry: RepoDriverEntry,
        replace: Boolean = true,
        onProgress: ((RepoInstallProgress) -> Unit)? = null,
    ): DriverInstallResult = withContext(Dispatchers.IO) {
        installs.withLock {
            installDriverPackage(active(sourceId), entry, replace, isDependency = false, onProgress = onProgress)
        }
    }

    private suspend fun installDriverPackage(
        snapshot: RepoSourceSnapshot,
        entry: RepoDriverEntry,
        replace: Boolean,
        isDependency: Boolean,
        onProgress: ((RepoInstallProgress) -> Unit)? = null,
    ): DriverInstallResult {
        val downloadPhase = if (isDependency) RepoInstallPhase.DOWNLOADING_DRIVER else RepoInstallPhase.DOWNLOADING_PACKAGE
        val installPhase = if (isDependency) RepoInstallPhase.INSTALLING_DRIVER else RepoInstallPhase.INSTALLING
        onProgress?.invoke(RepoInstallProgress(downloadPhase, entry.displayName, 0L, entry.sizeBytes))
        val bytes = download(snapshot, entry, DriverPackageLimits().maxArchiveBytes) { downloaded, total ->
            onProgress?.invoke(RepoInstallProgress(downloadPhase, entry.displayName, downloaded, total))
        }
        onProgress?.invoke(RepoInstallProgress(RepoInstallPhase.VERIFYING, entry.displayName))
        val name = "${entry.id}-${entry.version}.drpkg"
        val candidate = driverRepository.load(bytes, name)
        if (candidate.driverId != entry.id || candidate.version != entry.version ||
            candidate.driverFormat != entry.driverFormat
        ) throw RepoError.PackageMismatch()
        onProgress?.invoke(RepoInstallProgress(installPhase, entry.displayName))
        return driverRepository.installLoaded(bytes, candidate, replace)
    }

    suspend fun installDevice(
        sourceId: String,
        entry: RepoDeviceEntry,
        replace: Boolean = true,
        onProgress: ((RepoInstallProgress) -> Unit)? = null,
    ): RepoDeviceInstallResult = withContext(Dispatchers.IO) {
        installs.withLock {
            val snapshot = active(sourceId)
            val dependencies = entry.effectiveDriverRefs.distinct().mapNotNull { id ->
                val local = driverRepository.find(id)
                if (local?.isBuiltIn == true) return@mapNotNull null
                val candidates = snapshots.value.filter { it.source.enabled }.sortedBy { it.source.id != sourceId }
                val (owner, dependency) = candidates.mapNotNull { state ->
                    state.index?.drivers?.find { it.id == id }?.let { state to it }
                }.maxWithOrNull { a, b -> RepoSemVer.compare(a.second.version, b.second.version) }
                    ?: if (local == null) throw RepoError.MissingDriver(id) else return@mapNotNull null
                if (local != null && RepoSemVer.compare(dependency.version, local.version) <= 0) return@mapNotNull null
                owner to dependency
            }
            onProgress?.invoke(RepoInstallProgress(RepoInstallPhase.DOWNLOADING_PACKAGE, entry.displayName, 0L, entry.sizeBytes))
            val bytes = download(snapshot, entry, PackageLimits().maxArchiveBytes) { downloaded, total ->
                onProgress?.invoke(RepoInstallProgress(RepoInstallPhase.DOWNLOADING_PACKAGE, entry.displayName, downloaded, total))
            }
            onProgress?.invoke(RepoInstallProgress(RepoInstallPhase.VERIFYING, entry.displayName))
            val name = "${entry.id}-${entry.version}.dcpkg"
            val candidate = deviceRepository.load(bytes, name)
            if (candidate.packageId != entry.id || candidate.version != entry.version ||
                candidate.referencedDriverIds != entry.effectiveDriverRefs.toSet() || candidate.packageFormat != entry.packageFormat ||
                candidate.devices.size != entry.deviceCount || candidate.maxSchemaVersion != entry.schemaVersion ||
                (entry.devices.isNotEmpty() && entry.devices.map { it.id } != candidate.devices.map { it.definitionId })
            ) throw RepoError.PackageMismatch()
            val drivers = dependencies.mapNotNull { (owner, dependency) ->
                installDriverPackage(owner, dependency, replace = true, isDependency = true, onProgress = onProgress) as? DriverInstallResult.Installed
            }
            onProgress?.invoke(RepoInstallProgress(RepoInstallPhase.INSTALLING, entry.displayName))
            val result = deviceRepository.installLoaded(bytes, name, candidate, replace, updateSource = snapshot.source.url)
            RepoDeviceInstallResult(result, drivers)
        }
    }
}
