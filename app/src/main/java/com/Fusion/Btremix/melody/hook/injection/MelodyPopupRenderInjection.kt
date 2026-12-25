package com.Fusion.Btremix.melody.hook.injection

import android.app.Activity
import android.widget.ImageView
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol
import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog as C
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal class MelodyPopupRenderInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
) {
    // The non-exported singleInstance activity receives this snapshot only from the authenticated
    // main-process route. Its own bridge can still be cold when it starts preloading on a worker.
    private class Popup(
        val activity: WeakReference<Activity>,
        val mac: String,
        val icon: File?,
        val config: CompletableFuture<Any>,
        val earphone: Any,
    ) {
        val logged = AtomicBoolean()
    }

    @Volatile
    private var active: Popup? = null

    private fun method(role: String) = requireNotNull(MelodyAnchorSession.memberMethod(C.DISCOVERY_VIEW_MODEL, role))

    fun install() {
        val image = requireNotNull(MelodyAnchorSession.memberMethod(C.DISCOVERY_CONNECTED_STATE, "loadImage"))
        val vm = requireNotNull(MelodyAnchorSession.memberField(C.DISCOVERY_VIEW_MODEL, "viewModel"))
        fun matching(receiver: Any?, mac: Any?): Popup? {
            val popup = active ?: return null
            if (mac != popup.mac) return null
            val activity = popup.activity.get() ?: return null
            return popup.takeIf { vm.get(activity) === receiver }
        }
        module.hook(method("load")).intercept(XposedInterface.Hooker { chain ->
            val config = runCatching {
                val popup = matching(chain.thisObject, chain.args[2]) ?: return@runCatching null
                if (popup.logged.compareAndSet(false, true)) {
                    log.event("melody.popup.render_shortcircuit", "mac" to popup.mac, "icon" to (popup.icon != null))
                }
                popup.config
            }.onFailure { log.warn("melody.popup.load_failed", it) }.getOrNull()
            config ?: chain.proceed()
        })
        module.hook(method("project")).intercept(XposedInterface.Hooker { chain ->
            val vo = runCatching { matching(chain.thisObject, chain.args[0])?.earphone }
                .onFailure { log.warn("melody.popup.project_failed", it) }.getOrNull()
            vo ?: chain.proceed()
        })
        module.hook(image).intercept(XposedInterface.Hooker { chain ->
            runCatching {
                val icon = active?.icon ?: return@runCatching
                if (chain.args[1] != icon) return@runCatching
                val view = chain.args[0] as ImageView
                if (view.resources.getResourceEntryName(view.id) != "connected_foreground_anim") return@runCatching
                view.adjustViewBounds = true
                view.maxHeight = (168 * view.resources.displayMetrics.density).roundToInt()
                view.scaleType = ImageView.ScaleType.FIT_CENTER
            }.onFailure { log.warn("melody.popup.image_failed", it) }
            chain.proceed()
        })
        module.hook(method("destroy")).intercept(XposedInterface.Hooker { chain ->
            if (active?.activity?.get() === chain.thisObject) active = null
            chain.proceed()
        })
        // Arm last so an incomplete installation always delegates to the original implementation.
        module.hook(method("create")).intercept(XposedInterface.Hooker { chain ->
            val popup = runCatching { prepare(chain.thisObject as Activity) }
                .onFailure { log.warn("melody.popup.render_failed", it) }.getOrNull()
            active = popup
            val result = chain.proceed()
            // A cold :fg process may have started after the screen was locked.
            runCatching {
                val activity = popup?.activity?.get() ?: return@runCatching
                if (!P.unlocked(activity)) {
                    activity.finish()
                    log.event("melody.popup.skipped", "mac" to popup.mac, "reason" to "locked")
                }
            }.onFailure { log.warn("melody.popup.screen_failed", it) }
            result
        })
    }

    private fun prepare(activity: Activity): Popup? {
        val intent = activity.intent
        if (intent.getStringExtra("route_from") != P.ROUTE_FROM || !intent.hasExtra(P.EXTRA_BATTERY)) return null
        val mac = intent.getStringExtra(P.EXTRA_MAC)?.takeIf(MelodyMac::isMacAddress) ?: return null
        val overEar = intent.getStringExtra(P.EXTRA_OVER_EAR).toBoolean()
        val battery = P.decodeBattery(intent.getStringExtra(P.EXTRA_BATTERY), overEar) ?: return null
        val name = intent.getStringExtra(P.EXTRA_NAME) ?: return null
        val product = intent.getStringExtra(P.EXTRA_PRODUCT_ID) ?: return null
        val color = intent.getStringExtra(P.EXTRA_COLOR_ID)?.toIntOrNull() ?: return null
        val dir = File(activity.filesDir, P.ICON_DIR)
        val icon = File(dir, P.iconName(mac)).takeIf {
            intent.getStringExtra(P.EXTRA_ICON).toBoolean() && it.isFile && it.canRead()
        }
        val models = MelodyPopupModels(::method)
        val config = CompletableFuture.completedFuture(models.zipConfig(dir, icon))
        val earphone = models.earphone(mac, name, product, color, battery)
        return Popup(WeakReference(activity), mac, icon, config, earphone)
    }
}

/** Uses the resolved declaring classes, including the inherited root path setter. */
internal class MelodyPopupModels(private val method: (String) -> Method) {
    private fun newOwner(setter: String): Any =
        method(setter).declaringClass.getDeclaredConstructor().newInstance()

    private fun set(target: Any, role: String, value: Any) {
        method(role).invoke(target, value)
    }

    fun zipConfig(dir: File, icon: File?): Any {
        val animation = newOwner("setBatteryGroupStyle")
        set(animation, "setBatteryGroupStyle", 4)
        set(animation, "setShowTitleRes", true)
        set(animation, "setShowBatteryRes", true)
        set(animation, "setCloseDelay", 5_000L)
        if (icon != null) {
            val resource = newOwner("setPath")
            set(resource, "setPath", icon.name)
            set(animation, "setFgAnimRes", resource)
        }
        val states = newOwner("setConnectedState")
        set(states, "setConnectedState", animation)
        set(states, "setBackConnectedState", animation)
        val zip = newOwner("setDiscoveryStates")
        set(zip, "setRootPath", dir.absolutePath)
        set(zip, "setDiscoveryStates", states)
        return zip
    }

    // The client repository's initial IPC lookup can return null. Project at the VM boundary
    // before the host dereferences that DTO, leaving all non-popup DTO consumers untouched.
    fun earphone(mac: String, name: String, product: String, color: Int, levels: IntArray): Any {
        val vo = newOwner("setId")
        set(vo, "setId", mac)
        set(vo, "setName", name)
        set(vo, "setProductId", product)
        set(vo, "setProductColorId", color)
        set(vo, "setDeviceBonded", true)
        set(vo, "setConnectState", MelodyDeviceInfoProjection.STATE_CONNECTED)
        set(vo, "setDiscoveryState", 6) // Connected view in both supported state machines.
        for ((index, slot) in listOf("Left", "Right", "Box").withIndex()) {
            set(vo, "set${slot}Battery", levels[index])
            set(vo, "set${slot}Charging", levels[index + 3] == FluidCloudProtocol.CHG_CHARGING)
        }
        return vo
    }
}
