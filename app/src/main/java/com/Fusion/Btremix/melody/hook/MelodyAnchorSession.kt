package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast
import com.Fusion.Btremix.melody.api.MelodyAnchorEntry
import com.Fusion.Btremix.melody.api.MelodyAnchorLevel
import com.Fusion.Btremix.melody.api.MelodyAnchorProcessReport
import com.Fusion.Btremix.melody.hook.anchor.DexAnchorLookup
import com.Fusion.Btremix.melody.hook.anchor.DexKitAnchorLookup
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorHost
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorQuery
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorSpec
import com.Fusion.Btremix.melody.hook.anchor.MelodyMethodShape
import com.Fusion.Btremix.melody.hook.anchor.MelodyTypeRef
import com.Fusion.Btremix.melody.hook.anchor.NoDexAnchorLookup
import com.Fusion.Btremix.melody.hook.anchor.CandidateMismatch
import com.Fusion.Btremix.melody.hook.anchor.SymbolBundle
import com.Fusion.Btremix.melody.hook.anchor.dexType
import com.Fusion.Btremix.melody.hook.anchor.owner
import com.Fusion.Btremix.melody.hook.anchor.memberName
import java.lang.reflect.Method
import java.lang.reflect.Field

/**
 * Process-scoped host anchor resolution (M6, `HANDOFF_MELODY_M6_PLAN.md` §1/§2, revised after the first
 * real host update).
 *
 * One session per injected host process. [begin] is called once from `MelodyBridgeEntry` right after the
 * install fingerprint is known; every hook then resolves its class through [classes] / [classOrNull] (or
 * its method through [anchor] / [anchors]).
 *
 * Melody symbols are verified against their full descriptors before publication. Retain the
 * verified symbols after the installation pass because refresh callbacks execute later.
 */
internal object MelodyAnchorSession {

    /** A resolved class + the method to hook (method anchors only). */
    data class Anchor(val clazz: Class<*>, val method: Method?)

    private class State(
        val log: MelodyLog,
        val loader: ClassLoader,
        val processName: String,
        val hostPackage: String,
        val installId: String,
        val lookup: DexAnchorLookup,
        val cached: Map<String, List<MelodyAnchorEntry>>,
        val specs: Map<String, MelodyAnchorSpec>,
    ) {
        /** Class names already resolved this process, per anchor id. */
        val resolved = LinkedHashMap<String, List<String>>()

        /** Report rows, in resolution order; a multi-implementation anchor contributes several rows. */
        val entries = ArrayList<MelodyAnchorEntry>()

        val bundles = mutableMapOf<String, List<SymbolBundle>>()
        val members = java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Member>()
        var closed = false
        var dexkitScans = 0
    }

    @Volatile
    private var state: State? = null

    val hostPackage: String? get() = state?.hostPackage
    val processName: String? get() = state?.processName
    val installId: String? get() = state?.installId

    private class LazyDexAnchorLookup(
        private val apkPath: String,
        private val factory: (String) -> DexAnchorLookup,
    ) : DexAnchorLookup {
        private val lock = Any()

        @Volatile
        private var initialized = false
        private var delegate: DexAnchorLookup? = null

        private fun ensureDelegate(): DexAnchorLookup {
            delegate?.let { return it }
            return synchronized(lock) {
                delegate ?: runCatching { factory(apkPath) }
                    .getOrDefault(NoDexAnchorLookup)
                    .also {
                        delegate = it
                        initialized = true
                    }
            }
        }

        override fun findClasses(spec: MelodyAnchorSpec, resolveType: (MelodyTypeRef) -> Class<*>?): List<String> =
            ensureDelegate().findClasses(spec, resolveType)

        override fun symbols(spec: MelodyAnchorSpec) = ensureDelegate().symbols(spec)

        override fun close() {
            synchronized(lock) {
                if (initialized) {
                    runCatching { delegate?.close() }
                    delegate = null
                }
            }
        }
    }

    /**
     * Opens the session for one process. [cached] is the report already persisted for [installId] (empty
     * when the host was updated or the cache is cold). A blank [apkPath] disables the DexKit level; the
     * loader/baseline levels still work.
     */
    fun begin(
        log: MelodyLog = MelodyLog(null),
        loader: ClassLoader,
        processName: String,
        host: MelodyAnchorHost,
        installId: String,
        cached: MelodyAnchorProcessReport?,
        apkPath: String?,
        lookupFactory: (String) -> DexAnchorLookup = { DexKitAnchorLookup(it) },
    ) {
        val cachedSameInstall = cached?.anchors?.groupBy { it.id }.orEmpty()
        val lookup: DexAnchorLookup = if (apkPath.isNullOrBlank()) {
            NoDexAnchorLookup
        } else {
            LazyDexAnchorLookup(apkPath, lookupFactory)
        }
        state = State(
            log = log,
            loader = loader,
            processName = processName,
            hostPackage = host.hostPackage,
            installId = installId,
            lookup = lookup,
            cached = cachedSameInstall,
            specs = MelodyAnchorCatalog.forHost(host).associateBy { it.id },
        )
        log.event(
            "melody.anchor.session",
            "process" to processName,
            "host" to host.hostPackage,
            "install" to installId,
            "cached" to cachedSameInstall.size,
            "dexkit" to (lookup !is NoDexAnchorLookup),
        )
    }

    /** Ends the session and returns the report BtRemix should persist; the DexKit bridge is closed. */
    fun finish(): MelodyAnchorProcessReport? {
        val current = state ?: return null
        // Pre-resolve roles used exclusively by deferred callbacks, before closing the native index.
        current.specs.values.filter { it.usesSymbols() }
            .forEach { resolve(it, current, current.loader) }
        current.closed = true
        state = current // Publish the completed symbol tables to callback threads.
        val report = MelodyAnchorProcessReport(current.processName, current.entries.toList())
        runCatching { current.lookup.close() }
        current.log.event(
            "melody.anchor.resolved",
            "process" to current.processName,
            "hits" to report.hits,
            "total" to report.total,
            "dexkit_scans" to current.dexkitScans,
            "misses" to report.misses.joinToString(",") { it.id },
        )
        return report
    }

    /** Test hook: drops any open session without producing a report. */
    fun reset() {
        runCatching { state?.lookup?.close() }
        state = null
    }

    /**
     * Test seam: opens a session whose anchors are exactly [specs] (the catalog is not consulted), so the
     * resolution policy can be exercised on the JVM with a fake [DexAnchorLookup] and fixture classes.
     */
    internal fun beginForTest(
        specs: List<MelodyAnchorSpec>,
        loader: ClassLoader,
        lookup: DexAnchorLookup,
        cached: Map<String, MelodyAnchorEntry> = emptyMap(),
        log: MelodyLog = MelodyLog(null),
    ) = beginForTestMulti(
        specs = specs,
        loader = loader,
        lookup = lookup,
        cached = cached.mapValues { listOf(it.value) },
        log = log,
    )

    internal fun beginForTestMulti(
        specs: List<MelodyAnchorSpec>,
        loader: ClassLoader,
        lookup: DexAnchorLookup,
        cached: Map<String, List<MelodyAnchorEntry>> = emptyMap(),
        log: MelodyLog = MelodyLog(null),
    ) {
        state = State(
            log = log,
            loader = loader,
            processName = "test",
            hostPackage = MelodyAnchorHost.Melody.hostPackage,
            installId = "test-install",
            lookup = lookup,
            cached = cached,
            specs = specs.associateBy { it.id },
        )
    }

    /**
     * All concrete classes for [id]. Zero classes means "unresolvable" (the caller fail-opens); several
     * only happen for catalog entries explicitly marked `allowMultiple`.
     */
    fun classes(id: String, loader: ClassLoader = state?.loader ?: ClassLoader.getSystemClassLoader()): List<Class<*>> {
        val current = state
        val spec = current?.specs?.get(id) ?: MelodyAnchorCatalog.spec(id) ?: return emptyList()
        val names = resolve(spec, current, loader) ?: return emptyList()
        return names.mapNotNull { loadCandidate(it, loader) }
    }

    fun classOrNull(id: String, loader: ClassLoader = state?.loader ?: ClassLoader.getSystemClassLoader()): Class<*>? =
        classes(id, loader).firstOrNull()

    /** The single method anchor [id] (class + method); `null` when missing or ambiguous. */
    fun anchor(id: String, loader: ClassLoader = state?.loader ?: ClassLoader.getSystemClassLoader()): Anchor? =
        anchors(id, loader).firstOrNull()

    /** Every method anchor [id] resolved to (one for redirect/setgate/provider, two for `redirect.v0`). */
    fun anchors(id: String, loader: ClassLoader = state?.loader ?: ClassLoader.getSystemClassLoader()): List<Anchor> {
        val current = state
        val spec = current?.specs?.get(id) ?: MelodyAnchorCatalog.spec(id) ?: return emptyList()
        if (!spec.methodAnchor) return emptyList()
        val names = resolve(spec, current, loader) ?: return emptyList()
        return names.mapNotNull { name ->
            val cls = loadCandidate(name, loader) ?: return@mapNotNull null
            val method = if (current?.bundles?.containsKey(id) == true) memberMethod(id, "target", cls)
                else methodOf(cls, spec, cachedMethodName(current, spec.id, name), loader, 0)
            if (method == null) return@mapNotNull null
            Anchor(cls, method)
        }
    }

    private fun MelodyAnchorSpec.usesSymbols() =
        query is MelodyAnchorQuery.Graph || query is MelodyAnchorQuery.ManifestComponent ||
            (query is MelodyAnchorQuery.Fallback && query.queries.all { it is MelodyAnchorQuery.Graph })

    fun symbol(id: String, owner: Class<*>? = null): SymbolBundle? {
        val current = state ?: return null
        val spec = current.specs[id] ?: return null
        resolve(spec, current, current.loader)
        return current.bundles[id]?.singleOrNull { owner == null || it.className == owner.name }
    }

    fun memberMethod(id: String, role: String, owner: Class<*>? = null): Method? =
        symbol(id, owner)?.members?.get(role)?.let { member(it) as? Method }

    fun memberField(id: String, role: String): Field? =
        symbol(id)?.members?.get(role)?.let { member(it) as? Field }

    private fun Class<*>.descriptor(): String = when {
        isArray -> name.replace('.', '/')
        !isPrimitive -> name.dexType()
        else -> "VZBCSIJFD"["void boolean byte char short int long float double".split(' ').indexOf(name)].toString()
    }

    private fun member(signature: String): java.lang.reflect.Member? = runCatching {
        val current = state ?: return null
        current.members[signature]?.let { return it }
        val cls = loadCandidate(signature.owner, current.loader) ?: return null
        val suffix = signature.substringAfter("->")
        val found = if ('(' in suffix) {
            cls.declaredMethods.singleOrNull { m ->
                m.name == signature.memberName &&
                    m.name + m.parameterTypes.joinToString("", "(", ")") { it.descriptor() } +
                    m.returnType.descriptor() == suffix
            }?.apply { isAccessible = true }
        } else {
            cls.declaredFields.singleOrNull { it.name + ":" + it.type.descriptor() == suffix }
                ?.apply { isAccessible = true }
        }
        found?.also { current.members[signature] = it }
    }.getOrNull()

    private fun resolveSymbols(current: State, spec: MelodyAnchorSpec): List<String>? {
        val id = spec.id
        fun valid(rows: List<SymbolBundle>) =
            rows.size == (if (spec.allowMultiple) 2 else 1) &&
                rows.distinctBy { it.className }.size == rows.size && rows.all { row ->
                    loadCandidate(row.className, current.loader) != null &&
                        row.members.keys == MelodyAnchorCatalog.roles[id] &&
                        row.members.values.any { it.owner == row.className } &&
                        row.members.values.distinct().size == row.members.size &&
                        row.members.values.all { member(it) != null } &&
                        (!spec.methodAnchor || row.members["target"]?.owner == row.className)
                }
        var rows = current.cached[id].orEmpty().mapNotNull { entry ->
            entry.className?.let { SymbolBundle(it, entry.members) }
        }
        var mismatch: Int? = null
        var level = MelodyAnchorLevel.Cache
        if (!valid(rows)) {
            level = if (spec.query is MelodyAnchorQuery.ManifestComponent) MelodyAnchorLevel.Manifest else MelodyAnchorLevel.Dexkit
            if (level == MelodyAnchorLevel.Dexkit) current.dexkitScans++
            rows = runCatching { current.lookup.symbols(spec) }
                .onFailure {
                    mismatch = (it as? CandidateMismatch)?.count
                    current.log.warn("melody.anchor.$id", it)
                }.getOrDefault(emptyList())
        }
        if (!valid(rows)) {
            current.entries += MelodyAnchorEntry(id, null, null, MelodyAnchorLevel.Missing, candidates = mismatch ?: rows.size)
            current.resolved[id] = emptyList()
            return null
        }
        current.bundles[id] = rows
        rows.forEach {
            current.entries += MelodyAnchorEntry(id, it.className, it.members["target"]?.memberName, level, it.members, rows.size)
        }
        return rows.map { it.className }.also { current.resolved[id] = it }
    }

    // --- resolution ---------------------------------------------------------------------------------

    /**
     * Resolves [spec] to class names and records the report rows. Returns `null` when nothing resolved
     * (a miss is recorded as a `Missing` row).
     */
    private fun resolve(spec: MelodyAnchorSpec, current: State?, loader: ClassLoader): List<String>? {
        val cachedNames = current?.resolved?.get(spec.id)
        if (cachedNames != null) return cachedNames.takeIf { it.isNotEmpty() }

        if (current == null || current.closed) return null
        if (spec.usesSymbols()) {
            return resolveSymbols(current, spec)
        }

        // 1. persisted cache for the same install fingerprint.
        val cachedEntries = current.cached[spec.id]
        if (!cachedEntries.isNullOrEmpty()) {
            if (cachedEntries.all { it.missing }) {
                current.resolved[spec.id] = emptyList()
                current.entries += MelodyAnchorEntry(spec.id, null, null, MelodyAnchorLevel.Missing)
                current.log.event(
                    "melody.anchor.hit",
                    "hook" to spec.id,
                    "level" to MelodyAnchorLevel.Cache.wire,
                    "class" to "-",
                    "method" to "-",
                )
                return null
            }
            val validNames = ArrayList<String>()
            val validMethods = ArrayList<String?>()
            for (entry in cachedEntries) {
                if (entry.missing) continue
                val cls = entry.className?.let { loadCandidate(it, loader) } ?: continue
                if (spec.methodAnchor) {
                    val method = methodOf(cls, spec, entry.methodName, loader, 0) ?: continue
                    validNames += cls.name
                    validMethods += method.name
                } else if (matchesShape(cls, spec, loader)) {
                    validNames += cls.name
                    validMethods += entry.methodName
                }
            }
            if (validNames.isNotEmpty() && (spec.allowMultiple || validNames.size == 1)) {
                return record(current, spec, validNames, MelodyAnchorLevel.Cache, validMethods)
            }
        }

        // Legacy signature queries still require a stable owner and a verified shape.
        val baselineNames = ArrayList<String>()
        val baselineMethods = ArrayList<String?>()
        var renamed = false
        for (name in spec.baselineClasses) {
            if (name.substringAfterLast('.').length <= 2 || name.substringBefore('.').length <= 2) continue
            val cls = loadBaseline(name, loader) ?: continue
            if (!matchesShape(cls, spec, loader)) continue
            if (spec.methodAnchor) {
                val method = baselineMethod(cls, spec, loader) ?: continue
                val expected = (spec.query as? MelodyAnchorQuery.MethodSignature)?.methodName
                if (expected != null && method.name != expected) renamed = true
                baselineMethods += method.name
            } else {
                baselineMethods += null
            }
            baselineNames += cls.name
        }
        if (baselineNames.isNotEmpty() && (spec.allowMultiple || baselineNames.size == 1)) {
            val level = if (renamed) MelodyAnchorLevel.Rename else MelodyAnchorLevel.Baseline
            return record(current, spec, baselineNames, level, baselineMethods)
        }

        // 3. DexKit scan (global; the recorded package is obfuscated too).
        val candidates = dexCandidates(spec, current, loader)
        val chosen = when {
            candidates.isEmpty() -> emptyList()
            spec.allowMultiple -> candidates
            candidates.size == 1 -> candidates
            else -> {
                current.log.event("melody.anchor.ambiguous", "hook" to spec.id, "candidates" to candidates.size)
                emptyList()
            }
        }
        if (chosen.isNotEmpty()) {
            val methods = chosen.map { methodOf(it, spec, null, loader, 0)?.name }
            return record(current, spec, chosen.map { it.name }, MelodyAnchorLevel.Dexkit, methods)
        }

        current.resolved[spec.id] = emptyList()
        current.entries += MelodyAnchorEntry(spec.id, null, null, MelodyAnchorLevel.Missing)
        current.log.event(
            "melody.anchor.missing",
            "hook" to spec.id,
            "class" to spec.baselineClasses.joinToString(","),
            "feature" to spec.feature,
        )
        return null
    }

    private fun record(
        current: State,
        spec: MelodyAnchorSpec,
        names: List<String>,
        level: MelodyAnchorLevel,
        methods: List<String?>,
    ): List<String> {
        current.resolved[spec.id] = names
        names.forEachIndexed { index, name ->
            val method = methods.getOrNull(index)
            current.entries += MelodyAnchorEntry(spec.id, name, method, level)
            current.log.event(
                "melody.anchor.hit",
                "hook" to spec.id,
                "level" to level.wire,
                "class" to name,
                "method" to (method ?: "-"),
            )
        }
        return names
    }

    private fun dexCandidates(spec: MelodyAnchorSpec, current: State, loader: ClassLoader): List<Class<*>> {
        if (spec.query == MelodyAnchorQuery.BaselineOnly) return emptyList()
        current.dexkitScans += 1
        val resolveType: (MelodyTypeRef) -> Class<*>? = { ref -> resolveType(ref, loader, 0) }
        val names = runCatching { current.lookup.findClasses(spec, resolveType) }
            .onFailure { current.log.warn("melody.anchor.dexkit_failed", it) }
            .getOrDefault(emptyList())
        val resolved = ArrayList<Class<*>>()
        for (name in names) {
            val cls = loadCandidate(name, loader) ?: continue
            if (!spec.allowAbstract && java.lang.reflect.Modifier.isAbstract(cls.modifiers)) continue
            if (spec.methodAnchor && methodOf(cls, spec, null, loader, 0) == null) continue
            if (!spec.methodAnchor && !matchesShape(cls, spec, loader)) continue
            resolved += cls
        }
        return resolved.distinct()
    }

    // --- types / methods ----------------------------------------------------------------------------

    private fun resolveType(ref: MelodyTypeRef, loader: ClassLoader, depth: Int): Class<*>? {
        if (depth > MAX_TYPE_DEPTH) return null
        return when (ref) {
            is MelodyTypeRef.Of -> ref.clazz
            is MelodyTypeRef.Named -> Reflect.loadClass(ref.name, loader)
            is MelodyTypeRef.AnchorRef -> classes(ref.id, loader).firstOrNull()
        }
    }

    private fun baselineMethod(cls: Class<*>, spec: MelodyAnchorSpec, loader: ClassLoader): Method? {
        val query = spec.query
        if (query !is MelodyAnchorQuery.MethodSignature) return null
        return findMethodFor(cls, query.methodName, query.params, loader)
    }

    private fun methodOf(cls: Class<*>, spec: MelodyAnchorSpec, hint: String?, loader: ClassLoader, depth: Int): Method? {
        val query = spec.query
        if (query !is MelodyAnchorQuery.MethodSignature) return null
        return findMethodFor(cls, hint ?: query.methodName, query.params, loader)
    }

    /**
     * Finds a declared method by an optional name and a parameter shape in which any entry that cannot be
     * resolved (a host type we could not load) is treated as a wildcard.
     */
    private fun findMethodFor(cls: Class<*>, name: String?, params: List<MelodyTypeRef?>, loader: ClassLoader): Method? {
        val types = params.map { ref -> ref?.let { resolveType(it, loader, 0) } }
        if (name != null) {
            declaredMethod(cls, name, types)?.let { return it }
        }
        // No (or no longer a) matching name: fall back to a unique shape match, which is how a renamed
        // method on a kept class is found and reported as `melody.anchor.renamed`.
        return uniqueMethodByShape(cls, types)
    }

    private fun declaredMethod(cls: Class<*>, name: String, types: List<Class<*>?>): Method? {
        val exact = types.all { it != null }
        for (owner in Reflect.hierarchyOf(cls)) {
            for (method in runCatching { owner.declaredMethods }.getOrNull().orEmpty()) {
                if (method.isSynthetic || method.isBridge) continue
                if (method.name != name) continue
                if (method.parameterTypes.size != types.size) continue
                if (exact && !method.parameterTypes.contentEquals(types.filterNotNull().toTypedArray())) continue
                if (!exact && !wildcardMatch(method.parameterTypes, types)) continue
                runCatching { method.isAccessible = true }
                return method
            }
        }
        return null
    }

    /** The single declared method with the given shape, regardless of name; `null` when ambiguous. */
    private fun uniqueMethodByShape(cls: Class<*>, types: List<Class<*>?>): Method? {
        val exact = types.all { it != null }
        var match: Method? = null
        for (owner in Reflect.hierarchyOf(cls)) {
            for (method in runCatching { owner.declaredMethods }.getOrNull().orEmpty()) {
                if (method.isSynthetic || method.isBridge) continue
                if (method.parameterTypes.size != types.size) continue
                if (exact && !method.parameterTypes.contentEquals(types.filterNotNull().toTypedArray())) continue
                if (!exact && !wildcardMatch(method.parameterTypes, types)) continue
                if (match != null && match.name != method.name) return null
                match = method
            }
        }
        return match?.also { runCatching { it.isAccessible = true } }
    }

    private fun wildcardMatch(actual: Array<Class<*>>, expected: List<Class<*>?>): Boolean {
        for (index in actual.indices) {
            val want = expected.getOrNull(index) ?: continue
            if (!want.isAssignableFrom(actual[index]) && !actual[index].isAssignableFrom(want)) return false
        }
        return true
    }

    /** Light verification for [MelodyAnchorQuery.Structural] class anchors (method names/arities). */
    private fun matchesShape(cls: Class<*>, spec: MelodyAnchorSpec, loader: ClassLoader): Boolean {
        val signature = spec.query as? MelodyAnchorQuery.MethodSignature
        if (signature != null) {
            val method = findMethodFor(cls, signature.methodName, signature.params, loader) ?: return false
            return signature.returnType == null || resolveType(signature.returnType, loader, 0) == method.returnType
        }
        val query = spec.query as? MelodyAnchorQuery.Structural ?: return false
        for (shape in query.methods) {
            if (!declaresShape(cls, shape, loader)) return false
        }
        return true
    }

    private fun declaresShape(cls: Class<*>, shape: MelodyMethodShape, loader: ClassLoader): Boolean {
        val types = shape.params.map { ref -> ref?.let { resolveType(it, loader, 0) } }
        for (owner in Reflect.hierarchyOf(cls)) {
            for (method in runCatching { owner.declaredMethods }.getOrNull().orEmpty()) {
                if (shape.name != null && method.name != shape.name) continue
                if (method.parameterTypes.size != types.size) continue
                if (!wildcardMatch(method.parameterTypes, types)) continue
                return true
            }
        }
        return false
    }

    private fun cachedMethodName(current: State?, id: String, className: String): String? {
        val entries = current?.cached?.get(id) ?: return null
        return entries.firstOrNull { it.className == className }?.methodName
            ?: entries.firstOrNull()?.methodName
    }

    /** Baseline names are our own constants; no prefix filter applies. */
    private fun loadBaseline(name: String, loader: ClassLoader): Class<*>? =
        if (name.isEmpty()) null else Reflect.loadClass(name, loader)

    /** Candidate names (DexKit answers, persisted cache) must clear the platform denylist. */
    private fun loadCandidate(name: String, loader: ClassLoader): Class<*>? {
        if (!MelodyAnchorBroadcast.isRelocatableHostClass(name)) return null
        return Reflect.loadClass(name, loader)
    }

    private const val MAX_TYPE_DEPTH = 4
}
