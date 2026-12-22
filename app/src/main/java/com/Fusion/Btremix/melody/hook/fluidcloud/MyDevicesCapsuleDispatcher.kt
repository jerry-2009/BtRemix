package com.Fusion.Btremix.melody.hook.fluidcloud

import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import java.lang.reflect.Array as ReflectArray

class MyDevicesCapsuleDispatcher(
    private val helper: Class<*>,
    private val icon: Class<*>,
    private val action: () -> Class<*>,
    private val context: Any,
) {
    @Volatile var captured: Any? = null

    private fun instance(type: Class<*>): Any {
        runCatching { type.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null) }
            .getOrNull()?.let { return it }
        for (ctor in type.declaredConstructors.sortedBy { it.parameterCount }) {
            if (ctor.isSynthetic || ctor.parameterTypes.any { it.name.endsWith("DefaultConstructorMarker") }) continue
            runCatching {
                val args = ctor.parameterTypes.map {
                    when {
                        it.isInstance(context) -> context
                        it == icon && type != icon -> instance(icon)
                        it.isPrimitive -> ReflectArray.get(ReflectArray.newInstance(it, 1), 0)
                        else -> null
                    }
                }
                ctor.isAccessible = true
                return ctor.newInstance(*args.toTypedArray())
            }
        }
        error("No compatible constructor for $type")
    }

    fun dispatch(mode: Int, mac: String, model: String, name: String, battery: IntArray): Boolean {
        val target = captured ?: instance(helper).also { captured = it }
        val string = String::class.java
        val signature = arrayOf(string, string, string, IntArray::class.java, Boolean::class.javaPrimitiveType!!)
        runCatching { helper.getDeclaredField("b").apply { isAccessible = true }.setLong(target, 0L) }
        fun show() = runCatching {
            helper.getDeclaredMethod("f", *signature, Boolean::class.javaPrimitiveType!!)
                .apply { isAccessible = true }.invoke(target, mac, model, name, battery, false, false) != false
        }.getOrDefault(false)

        fun update() = runCatching {
            val json = helper.getDeclaredMethod("b", *signature).apply { isAccessible = true }
                .invoke(target, mac, model, name, battery, false)?.toString()?.takeIf { it.isNotBlank() }
                ?: return@runCatching false
            val type = action()
            type.getDeclaredMethod("updateCapsule", string).apply { isAccessible = true }
                .invoke(instance(type), json) != false
        }.getOrDefault(false)

        return if (mode == P.MODE_UPDATE) update() || show() else show() || update()
    }
}
