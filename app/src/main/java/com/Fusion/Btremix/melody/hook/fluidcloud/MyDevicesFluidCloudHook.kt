package com.Fusion.Btremix.melody.hook.fluidcloud

import android.app.Application
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.Fusion.Btremix.melody.hook.MelodyLog
import java.util.concurrent.atomic.AtomicBoolean
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import io.github.libxposed.api.XposedInterface
import java.security.MessageDigest
import java.util.concurrent.Executors

private data class Capsule(val overEar: Boolean, val bitmap: Bitmap?, val file: String)
private val registrationStarted = AtomicBoolean(false)
private val TLS_CAPSULE = ThreadLocal<Capsule>()

class MyDevicesFluidCloudHook(private val module: XposedInterface) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "FluidIcon").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    fun install() {
        module.hook(Application::class.java.getMethod("onCreate")).intercept(XposedInterface.Hooker { chain ->
            val app = chain.thisObject as Application
            if (app.packageName == P.TARGET_PACKAGE) {
                runCatching { register(app) }.onFailure { Log.w(MelodyLog.TAG, "fluid.registration.failed", it) }
            }
            chain.proceed()
        })
    }

    private fun register(app: Application) {
        if (!registrationStarted.compareAndSet(false, true)) return
        val loader = app.classLoader
        val prefix = "com.heytap.mydevices.plugin.airpods.core."
        val helper = loader.loadClass(prefix + "AirpodsCapsuleHelper")
        val icon = loader.loadClass(prefix + "AirpodsIconHelper")
        val dispatcher = MyDevicesCapsuleDispatcher(helper, icon, {
            loader.loadClass("com.oplus.mydevices.seedling.CoreSeedlingAction")
        }, app)
        for (member in helper.declaredConstructors.toList() + listOfNotNull(dispatcher.showMethod)) {
            runCatching {
                module.hook(member).intercept(XposedInterface.Hooker { chain ->
                    val result = chain.proceed()
                    chain.thisObject?.let { dispatcher.captured = it }
                    result
                })
            }
        }
        // Only accept a unique companion reachable from the helper with both capability checks.
        val checks = runCatching { helper.declaredFields.map { it.type }.distinct().filter {
            it.name.endsWith("\$Companion") || it.enclosingClass != null
        }.mapNotNull { type ->
            val methods = type.declaredMethods.filter { it.returnType == Boolean::class.javaPrimitiveType && !it.isSynthetic }
            val available = methods.singleOrNull { it.parameterCount == 0 } ?: return@mapNotNull null
            val overEar = methods.singleOrNull { it.parameterCount == 1 } ?: return@mapNotNull null
            listOf(available, overEar)
        }.singleOrNull() }.getOrNull().orEmpty().ifEmpty {
            runCatching { loader.loadClass("aa.b2\$a") }.getOrNull()?.declaredMethods?.filter {
                it.returnType == Boolean::class.javaPrimitiveType &&
                    (it.name == "r" && it.parameterCount == 0 || it.name == "s" && it.parameterCount == 1)
            }.orEmpty()
        }
        checks.forEach { method ->
            runCatching {
                module.hook(method).intercept(XposedInterface.Hooker { chain ->
                    val ctx = TLS_CAPSULE.get()
                    if (ctx == null) chain.proceed() else method.parameterCount == 0 || ctx.overEar
                })
            }
        }
        val save = icon.declaredMethods.filter {
            it.parameterTypes.contentEquals(arrayOf(Bitmap::class.java, String::class.java)) &&
                it.returnType == Uri::class.java
        }.singleOrNull()
        icon.declaredMethods.filter { it.name == "getCapsuleIconUri" }.forEach { method ->
            runCatching {
                module.hook(method).intercept(XposedInterface.Hooker { chain ->
                    val ctx = TLS_CAPSULE.get()
                    if (ctx?.bitmap == null || save == null) chain.proceed()
                    else runCatching {
                        save.isAccessible = true
                        val uri = save.invoke(chain.thisObject, ctx.bitmap, ctx.file) as? Uri
                            ?: return@runCatching null
                        Log.i(MelodyLog.TAG, "fluid.icon.injected")
                        if (method.returnType == String::class.java) uri.toString() else uri
                    }.getOrNull() ?: chain.proceed()
                })
            }
        }

        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != P.ACTION_CAPSULE || sentFromPackage != P.MODULE_PACKAGE) return
                val mac = intent.getStringExtra(P.EXTRA_MAC) ?: return
                val model = intent.getStringExtra(P.EXTRA_MODEL) ?: return
                val name = intent.getStringExtra(P.EXTRA_NAME) ?: model
                val mode = intent.getIntExtra(P.EXTRA_MODE, 0)
                val battery = intent.getIntArrayExtra(P.EXTRA_BATTERY) ?: return
                if (mode !in P.MODE_SHOW..P.MODE_UPDATE || !P.isValidBatteryArray(battery)) return
                val pending = goAsync()
                worker.execute {
                    val ctx = runCatching { decode(app, intent, mac) }.getOrNull()
                        ?: Capsule(intent.getBooleanExtra(P.EXTRA_OVER_EAR, false), null, "")
                    main.post {
                        TLS_CAPSULE.set(ctx)
                        try {
                            check(dispatcher.dispatch(mode, mac, model, name, battery))
                            Log.i(MelodyLog.TAG, "fluid.capsule.dispatched mode=$mode")
                        } catch (error: Throwable) {
                            Log.w(MelodyLog.TAG, "fluid.capsule.failed mode=$mode", error)
                        } finally {
                            TLS_CAPSULE.remove()
                            pending.finish()
                        }
                    }
                }
            }
        }, IntentFilter(P.ACTION_CAPSULE), Context.RECEIVER_EXPORTED)
        Log.i(MelodyLog.TAG, "fluid.receiver.registered")
    }

    private fun decode(app: Application, intent: Intent, mac: String): Capsule? {
        val uri = MelodyArtworkContract.buildUriString(mac)
        if (intent.getStringExtra(P.EXTRA_URI) != uri) return null
        val bytes = intent.getByteArrayExtra(P.EXTRA_ICON)?.takeIf { it.size <= P.MAX_INLINE_ICON_BYTES }
            ?: app.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } ?: return null
        if (!MelodyArtworkContract.isValidPng(bytes)) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val size = maxOf(options.outWidth, options.outHeight)
        if (size !in 1..32768) return null
        options.inJustDecodeBounds = false
        while (size / options.inSampleSize.coerceAtLeast(1) > P.CAPSULE_ICON_SIZE_PX * 2) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val scale = P.CAPSULE_ICON_SIZE_PX.toFloat() / maxOf(raw.width, raw.height)
        val bitmap = if (scale >= 1) raw else Bitmap.createScaledBitmap(raw,
            (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).take(4).joinToString("") { "%02x".format(it) }
        return Capsule(intent.getBooleanExtra(P.EXTRA_OVER_EAR, false), bitmap, P.buildCapsuleWebpFileName(mac, hash))
    }
}
