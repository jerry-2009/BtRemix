package com.Fusion.Btremix.melody.hook.injection

import android.os.SystemClock
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.api.MelodyWhitelistIdentity
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClient
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * M3.4 in-memory whitelist-repository injection (`HANDOFF_MELODY_M3_PLAN.md` §4 M3.4 fallback,
 * `COLOROS_MELODY_ANALYSIS.md` §B/§I1).
 *
 * Why the Provider injection was not enough: the device-centre card is built in the host's **main**
 * process by `com.oplus.melody.app.discovery` / `h9.m` (`EarDeviceCardRepository`), and that code asks
 * the *in-memory* repository — `c9.a.f().c(productId, deviceName)` — whether the bonded headset is a
 * supported model. `c9.a` (`WhitelistRepository`) has two implementations:
 *
 * - `com.oplus.melody.model.repository.whitelist.a` (`WhitelistRepositoryServerImpl`, main process):
 *   answers from the whitelist file/Room data, **never** from the provider — so our `find_whitelist`
 *   row is invisible to it and the card is skipped;
 * - `c9.b` (`WhitelistRepositoryClientImpl`, `:fg`): answers from a cache filled by querying the
 *   provider, so it would see our row, but only after its cache is refreshed.
 *
 * The device run confirmed exactly this: a positive `find_whitelist` answer and a synthesised
 * `DeviceInfo`, yet `melody.devicecard.query` answered `count=0` and no entry appeared.
 *
 * This hook answers the two lookups (`a(mac)` and `c(productId, deviceName)`) for a managed device when
 * the official implementation has nothing, returning a real `WhitelistConfigDTO` rebuilt from the
 * envelope's `whitelist` JSON by the **host's own parser** (`JsonUtils.c(String, Type)`), so the
 * object is indistinguishable from one the host loaded itself.
 *
 * The panel observes a separate LiveData stream. Wrap it lazily on emission, forwarding every
 * non-null official value unchanged so a cold bridge cannot skip wrapping. Never hook the global merged mapper.
 */
internal class MelodyWhitelistRepositoryInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
) {

    private val dtos = ConcurrentHashMap<String, Any>()

    @Volatile
    private var managed: Pair<Long, Set<String>>? = null

    fun install() {
        val dtoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.DTO_WHITELIST_CONFIG, loader)
        if (dtoClass == null) {
            log.event("melody.anchor.missing", "hook" to "whitelist_repo", "class" to DTO_CLASS)
            return
        }
        var installed = false
        for (cls in MelodyAnchorSession.classes(MelodyAnchorCatalog.WHITELIST_REPO_IMPL, loader)) {
            installed = hookByMac(cls) || installed
            installed = hookByIdOrName(cls) || installed
        }
        installed = hookPanelLiveDataMapper() || installed
        if (!installed) {
            log.event("melody.anchor.missing", "hook" to "whitelist_repo", "classes" to IMPL_CLASSES.joinToString(","))
        }
    }

    /** Use the host's own transformation so lifecycle ownership stays with its LiveData. */
    private fun hookPanelLiveDataMapper(): Boolean {
        val id = MelodyAnchorCatalog.WHITELIST_REPO_MAPPER
        val source = MelodyAnchorSession.memberMethod(id, "liveData") ?: return false
        val map = MelodyAnchorSession.memberMethod(id, "map") ?: return false
        val mapper = map.parameterTypes.getOrNull(1)?.takeIf { it.isInterface } ?: return false
        val apply = mapper.methods.singleOrNull { it.name == "apply" && it.parameterCount == 1 } ?: return false
        module.hook(source).intercept(XposedInterface.Hooker { chain ->
            val official = chain.proceed() ?: return@Hooker null
            runCatching {
                val key = chain.args.getOrNull(0) as? String
                val name = chain.args.getOrNull(1) as? String
                val transform = java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(mapper)) { proxy, m, args ->
                    when {
                        m == apply -> args?.firstOrNull() ?: runCatching {
                            answer("byLiveData", key, name, source.declaringClass.name)
                        }.getOrNull()
                        m.name == "equals" -> proxy === args?.firstOrNull()
                        m.name == "hashCode" -> System.identityHashCode(proxy)
                        m.name == "toString" -> "WhitelistTransform"
                        else -> null
                    }
                }
                map.invoke(null, official, transform)?.takeIf { source.returnType.isInstance(it) }
            }.getOrNull() ?: official
        })
        log.event("melody.anchor.hooked", "hook" to "whitelist_repo.liveData", "class" to source.declaringClass.name, "method" to source.name)
        return true
    }

    /** `a(String macAddress) -> WhitelistConfigDTO` */
    private fun hookByMac(cls: Class<*>): Boolean {
        val method = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.WHITELIST_REPO_IMPL, "byMac", cls) ?: return false
        if (method.returnType.name != DTO_CLASS) return false
        module.hook(method).intercept(XposedInterface.Hooker { chain ->
            chain.proceed() ?: runCatching {
                answer(
                    via = "byMac",
                    key = chain.args.getOrNull(0) as? String,
                    selection = null,
                    owner = cls.simpleName,
                )
            }.getOrNull()
        })
        log.event("melody.anchor.hooked", "hook" to "whitelist_repo.byMac", "class" to cls.name, "method" to method.name)
        return true
    }

    /** `c(String productId, String deviceName) -> WhitelistConfigDTO` */
    private fun hookByIdOrName(cls: Class<*>): Boolean {
        val method = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.WHITELIST_REPO_IMPL, "byIdName", cls) ?: return false
        if (method.returnType.name != DTO_CLASS) return false
        module.hook(method).intercept(XposedInterface.Hooker { chain ->
            chain.proceed() ?: runCatching {
                answer(
                    via = "byProduct",
                    key = chain.args.getOrNull(0) as? String,
                    selection = chain.args.getOrNull(1) as? String,
                    owner = cls.simpleName,
                )
            }.getOrNull()
        })
        log.event(
            "melody.anchor.hooked",
            "hook" to "whitelist_repo.byProduct",
            "class" to cls.name,
            "method" to method.name,
        )
        return true
    }

    /**
     * Answers a `WhitelistUtils.a(Collection, productId, name)` lookup (the host's *collection* search,
     * which our repository hooks never see) on behalf of [MelodyWhitelistLookupInjection].
     *
     * Returns `null` for anything this process does not manage, so the caller falls back to the host.
     */
    internal fun answerByProduct(productId: String?, deviceName: String?): Any? =
        answer(via = "byLookupProduct", key = productId, selection = deviceName, owner = LOOKUP_OWNER)

    /** Answers a `WhitelistUtils.b(BluetoothDevice, Collection)` lookup; `null` when unmanaged. */
    internal fun answerByMac(mac: String?): Any? =
        answer(via = "byLookupMac", key = mac, selection = null, owner = LOOKUP_OWNER)

    /**
     * The whole-list view (`g()`/`i()`), used by the panel and by `EarDeviceCardRepository` when it
     * enumerates models. It is not hooked: the device-centre card path goes through `c(...)`, and
     * rewriting a 94-entry list on every refresh would be a much larger change for the same result.
     */
    private fun answer(via: String, key: String?, selection: String?, owner: String): Any? {
        val client = MelodyBridgeClients.existing() ?: return null
        val mac = matchManaged(client, key, selection) ?: return null
        val dto = dtoFor(client, mac) ?: return null
        log.event(
            "melody.inject.whitelist_repo",
            "mac" to mac,
            "via" to via,
            "impl" to owner,
            "key" to key,
            "name" to selection,
        )
        return dto
    }

    /**
     * Which managed device the host is asking about: `a(mac)` matches by address, `c(productId, name)`
     * by either encoding of the product id (the host mixes decimal and hex, M3.0) or, when the card
     * code has no product id for a bonded device, by the Bluetooth name.
     */
    private fun matchManaged(client: MelodyBridgeClient, key: String?, name: String?): String? {
        val macs = managedMacs(client)
        if (macs.isEmpty()) return null

        key?.takeIf(MelodyMac::isMacAddress)?.let { mac ->
            val normalized = MelodyMac.normalize(mac)
            if (normalized in macs) return normalized
        }

        val product = key?.trim().orEmpty()
        val wanted = name?.trim().orEmpty()
        val identities = macs.mapNotNull { mac -> client.whitelistIdentityFast(mac)?.let { mac to it } }
        if (product.isNotEmpty()) {
            identities.firstOrNull { (_, identity) -> matchesProduct(identity, product) }
                ?.let { return it.first }
        }
        if (wanted.isEmpty()) return null
        return MelodyProviderMerge.uniqueIdentityByName(identities.map { it.second }, wanted)
            ?.mac
            ?.let(MelodyMac::normalize)
    }

    private fun matchesProduct(identity: MelodyWhitelistIdentity, product: String): Boolean {
        val token = product.removePrefix("0x").removePrefix("0X").uppercase()
        return token == identity.hexId.uppercase() ||
            product == identity.decimalId ||
            token.toLongOrNull(16)?.toString() == identity.decimalId
    }

    /** Rebuilds (once per device) the DTO the host would have loaded for itself. */
    private fun dtoFor(client: MelodyBridgeClient, mac: String): Any? {
        dtos[mac]?.let { return it }
        val identity = client.whitelistIdentityFast(mac) ?: return null
        val dtoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.DTO_WHITELIST_CONFIG, loader) ?: return null
        val parsed = parse(identity, dtoClass) ?: run {
            log.event("melody.inject.whitelist_repo.parse_failed", "mac" to mac)
            return null
        }
        // A silently-empty parse would hand the host a device with no name/id; verify before use.
        val parsedId = Reflect.callString(parsed, "getId")
        val parsedName = Reflect.callString(parsed, "getName")
        if (parsedId.isNullOrBlank() || parsedName.isNullOrBlank()) {
            log.event(
                "melody.inject.whitelist_repo.parse_failed",
                "mac" to mac,
                "id" to parsedId,
                "name" to parsedName,
            )
            return null
        }
        dtos[mac] = parsed
        return parsed
    }

    /** The host's own JSON helper first; a plain reflective Gson is the fallback. */
    private fun parse(identity: MelodyWhitelistIdentity, dtoClass: Class<*>): Any? {
        val parser = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_WHITELIST_CONFIG, "parse")
        runCatching { parser?.invoke(null, identity.whitelistJson, dtoClass) }.getOrNull()?.let { return it }
        val gsonClass = Reflect.loadClass(GSON_CLASS, loader) ?: return null
        val gson = Reflect.newInstance(gsonClass) ?: return null
        return Reflect.invoke2(gson, "fromJson", identity.whitelistJson, dtoClass)
    }

    private fun managedMacs(client: MelodyBridgeClient): Set<String> {
        val now = SystemClock.elapsedRealtime()
        val cached = managed
        if (cached != null && now - cached.first <= MANAGED_TTL_MS) return cached.second
        val next = runCatching { client.managedMacsFast().toSet() }.getOrDefault(emptySet())
        managed = now to next
        return next
    }

    private companion object {
        const val DTO_CLASS = "com.oplus.melody.common.data.WhitelistConfigDTO"
        const val GSON_CLASS = "com.google.gson.Gson"

        /**
         * `WhitelistRepositoryServerImpl` (main process, the one the card code uses) and
         * `WhitelistRepositoryClientImpl` (`:fg`). Both are resolved leniently: a host update that
         * drops one only costs that process.
         */
        val IMPL_CLASSES = listOf(
            "com.oplus.melody.model.repository.whitelist.a",
            "c9.b",
        )

        const val MANAGED_TTL_MS = 2_000L

        /** `owner` used by [MelodyWhitelistLookupInjection]'s answers, so the log tells them apart. */
        const val LOOKUP_OWNER = "whitelist_lookup"
    }
}
