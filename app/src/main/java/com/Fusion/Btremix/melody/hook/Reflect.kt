package com.Fusion.Btremix.melody.hook

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Reflection helpers for the host (`com.oplus.melody`) classpath.
 *
 * The module compiles against the Android SDK only: the host ships R8-minified
 * `androidx.preference`, COUI widgets and its own btsdk types, so nothing from those packages may be
 * referenced by name at compile time. Every lookup here is name/parameter-shape based, tolerant of
 * renames, and returns `null` instead of throwing — M1 must never break the host.
 *
 * All metadata lookups (`hierarchy`, `declaredMethods`, `declaredFields`, named/typed slots) are
 * memoized per `Class<*>` so steady-state panel refreshes pay a map read rather than ART scans.
 */
internal object Reflect {

    private val MISSING = Any()

    private data class ClassNameKey(val cls: Class<*>, val name: String)
    private data class MethodShapeKey(val cls: Class<*>, val name: String, val params: List<Class<*>>)
    private data class ClassPairKey(val owner: Class<*>, val type: Class<*>)
    private data class ClassNamesKey(val cls: Class<*>, val names: List<String>)

    private val hierarchyCache = ConcurrentHashMap<Class<*>, List<Class<*>>>()
    private val declaredMethodsCache = ConcurrentHashMap<Class<*>, List<Method>>()
    private val declaredFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    private val noArgMethodCache = ConcurrentHashMap<ClassNameKey, Any>()
    private val methodShapeCache = ConcurrentHashMap<MethodShapeKey, Any>()
    private val singleArgMethodsCache = ConcurrentHashMap<ClassNameKey, List<Method>>()
    private val fieldsByNamesCache = ConcurrentHashMap<ClassNamesKey, List<Field>>()
    private val typedFieldsCache = ConcurrentHashMap<ClassPairKey, List<Field>>()
    private val stringFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()

    fun loadClass(name: String, loader: ClassLoader): Class<*>? = runCatching {
        Class.forName(name, false, loader)
    }.getOrNull()

    fun hierarchyList(cls: Class<*>): List<Class<*>> =
        hierarchyCache.getOrPut(cls) {
            val out = ArrayList<Class<*>>(6)
            var current: Class<*>? = cls
            while (current != null && current != Any::class.java) {
                out += current
                current = current.superclass
            }
            out
        }

    fun declaredMethodsOf(cls: Class<*>): List<Method> =
        declaredMethodsCache.getOrPut(cls) {
            runCatching { cls.declaredMethods.toList() }.getOrDefault(emptyList())
        }

    fun declaredFieldsOf(cls: Class<*>): List<Field> =
        declaredFieldsCache.getOrPut(cls) {
            runCatching { cls.declaredFields.toList() }.getOrDefault(emptyList())
        }

    /** Walks the hierarchy (including [cls]) looking for a declared method with the exact shape. */
    fun findMethod(cls: Class<*>?, name: String, params: Array<Class<*>>): Method? {
        if (cls == null) return null
        if (params.isEmpty()) return findNoArgMethod(cls, name)
        val key = MethodShapeKey(cls, name, params.toList())
        val cached = methodShapeCache[key]
        if (cached != null) return cached as? Method
        var resolved: Method? = null
        for (type in hierarchyList(cls)) {
            val method = runCatching { type.getDeclaredMethod(name, *params) }.getOrNull()
            if (method != null) {
                runCatching { method.isAccessible = true }
                resolved = method
                break
            }
        }
        methodShapeCache[key] = resolved ?: MISSING
        return resolved
    }

    /**
     * Fallback for R8-renamed methods: returns the single method on the hierarchy whose parameter
     * types match exactly, regardless of its name. Ambiguity (two differently named candidates)
     * returns `null`, because guessing the wrong method is worse than reporting a missing anchor.
     */
    fun findUniqueMethodByParams(cls: Class<*>?, params: Array<Class<*>>): Method? {
        if (cls == null) return null
        var match: Method? = null
        for (type in hierarchyList(cls)) {
            for (method in declaredMethodsOf(type)) {
                if (method.isSynthetic || method.isBridge) continue
                if (method.parameterTypes.size != params.size) continue
                if (!method.parameterTypes.contentEquals(params)) continue
                if (match != null && match.name != method.name) return null
                match = method
            }
        }
        return match?.also { runCatching { it.isAccessible = true } }
    }

    /** Finds a declared no-argument method by walking the hierarchy. */
    fun findNoArgMethod(cls: Class<*>?, name: String): Method? {
        if (cls == null) return null
        val key = ClassNameKey(cls, name)
        val cached = noArgMethodCache[key]
        if (cached != null) return cached as? Method
        var resolved: Method? = null
        for (type in hierarchyList(cls)) {
            val method = runCatching { type.getDeclaredMethod(name) }.getOrNull()
            if (method != null) {
                runCatching { method.isAccessible = true }
                resolved = method
                break
            }
        }
        noArgMethodCache[key] = resolved ?: MISSING
        return resolved
    }

    /**
     * Like [findMethod] but only accepts a declaration owned by the host (`com.oplus.*`). This keeps
     * e.g. an `onResume` hook limited to `DetailMainActivity` instead of firing for every Activity in
     * the process through `Activity.onResume`.
     */
    fun findHostDeclaredMethod(cls: Class<*>?, name: String, params: Array<Class<*>> = emptyArray()): Method? {
        if (cls == null) return null
        for (type in hierarchyList(cls)) {
            if (!type.name.startsWith(HOST_PACKAGE_PREFIX)) continue
            val method = runCatching { type.getDeclaredMethod(name, *params) }.getOrNull() ?: continue
            runCatching { method.isAccessible = true }
            return method
        }
        return null
    }

    fun call(target: Any?, name: String): Any? {
        if (target == null) return null
        val method = findNoArgMethod(target.javaClass, name) ?: return null
        return runCatching { method.invoke(target) }.getOrNull()
    }

    fun callBoolean(target: Any?, name: String): Boolean? = call(target, name) as? Boolean

    fun callInt(target: Any?, name: String): Int? = call(target, name) as? Int

    /** Invokes a single-`int`-argument method by name (e.g. `PreferenceGroup.getPreference(int)`). */
    fun callWithInt(target: Any?, name: String, value: Int): Any? {
        if (target == null) return null
        val method = findMethod(target.javaClass, name, INT_PARAMS) ?: return null
        return runCatching { method.invoke(target, value) }.getOrNull()
    }

    fun callString(target: Any?, name: String): String? = call(target, name)?.toString()

    /** Invokes a single-argument method by name and returns its value (e.g. `PreferenceGroup.findPreference`). */
    fun callSingleArg(target: Any?, name: String, value: Any?): Any? {
        if (target == null) return null
        for (method in singleArgMethodsOf(target.javaClass, name)) {
            if (value != null && !method.parameterTypes[0].isInstance(value)) continue
            val result = runCatching { method.invoke(target, value) }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    fun callCharSequence(target: Any?, name: String): CharSequence? = call(target, name) as? CharSequence

    /** Reads the first readable instance field matching one of [names] on the hierarchy. */
    fun readField(target: Any?, vararg names: String): Any? {
        if (target == null || names.isEmpty()) return null
        for (field in fieldsForNames(target.javaClass, names)) {
            val value = runCatching { field.get(target) }.getOrNull()
            if (value != null) return value
        }
        return null
    }

    /**
     * Reads the first readable instance field whose declared type matches [type].
     *
     * M3.4 needs this to find the host's own Bluetooth handles without knowing the obfuscated field
     * names (`BRClientDevice`/`BaseBRConnection` are re-obfuscated every release, but the field *types*
     * - `BluetoothDevice`, `BluetoothSocket` - are framework classes the host cannot rename).
     */
    fun readFieldOfType(target: Any?, type: Class<*>): Any? {
        if (target == null) return null
        val fields = typedFieldsCache.getOrPut(ClassPairKey(target.javaClass, type)) {
            buildList {
                for (owner in hierarchyList(target.javaClass)) {
                    for (field in declaredFieldsOf(owner)) {
                        if (field.isSynthetic || Modifier.isStatic(field.modifiers)) continue
                        if (!type.isAssignableFrom(field.type)) continue
                        runCatching { field.isAccessible = true }
                        add(field)
                    }
                }
            }
        }
        for (field in fields) {
            val value = runCatching { field.get(target) }.getOrNull()
            if (value != null) return value
        }
        return null
    }

    /** Reads the first non-null `String` field on the hierarchy that satisfies [predicate]. */
    fun readStringFieldWhere(target: Any?, predicate: (String) -> Boolean): String? {
        if (target == null) return null
        val fields = stringFieldsCache.getOrPut(target.javaClass) {
            buildList {
                for (owner in hierarchyList(target.javaClass)) {
                    for (field in declaredFieldsOf(owner)) {
                        if (field.isSynthetic || Modifier.isStatic(field.modifiers)) continue
                        if (field.type != String::class.java) continue
                        runCatching { field.isAccessible = true }
                        add(field)
                    }
                }
            }
        }
        for (field in fields) {
            val value = runCatching { field.get(target) as? String }.getOrNull() ?: continue
            if (predicate(value)) return value
        }
        return null
    }

    /**
     * Writes an instance field by any of [names], coercing [value] to the field's own type.
     *
     * Used as the fallback when the host's setter is missing or was renamed: the `DeviceInfo` fields
     * (`mProductId`, `mIsSupportSpp`, ...) are the ones the analysis report lists as stable.
     */
    fun writeField(target: Any?, names: Array<String>, value: Any?): Boolean {
        if (target == null || names.isEmpty()) return false
        for (field in fieldsForNames(target.javaClass, names)) {
            val coerced = coerce(value, field.type) ?: continue
            val written = runCatching { field.set(target, coerced) }.isSuccess
            if (written) return true
        }
        return false
    }

    /** Invokes a single-argument method by name; `false` when it does not exist or throws. */
    fun invokeSingleArg(target: Any?, name: String, value: Any?): Boolean {
        if (target == null) return false
        for (method in singleArgMethodsOf(target.javaClass, name)) {
            val coerced = coerce(value, method.parameterTypes[0]) ?: continue
            val invoked = runCatching { method.invoke(target, coerced) }.isSuccess
            if (invoked) return true
        }
        return false
    }

    private fun singleArgMethodsOf(cls: Class<*>, name: String): List<Method> =
        singleArgMethodsCache.getOrPut(ClassNameKey(cls, name)) {
            buildList {
                for (owner in hierarchyList(cls)) {
                    for (method in declaredMethodsOf(owner)) {
                        if (method.name != name || method.parameterTypes.size != 1) continue
                        runCatching { method.isAccessible = true }
                        add(method)
                    }
                }
            }
        }

    private fun fieldsForNames(cls: Class<*>, names: Array<out String>): List<Field> {
        val nameList = names.toList()
        return fieldsByNamesCache.getOrPut(ClassNamesKey(cls, nameList)) {
            val nameSet = nameList.toHashSet()
            buildList {
                for (owner in hierarchyList(cls)) {
                    for (field in declaredFieldsOf(owner)) {
                        if (field.isSynthetic || Modifier.isStatic(field.modifiers)) continue
                        if (field.name !in nameSet) continue
                        runCatching { field.isAccessible = true }
                        add(field)
                    }
                }
            }
        }
    }

    /**
     * Invokes a static two-argument method whose parameter types accept [first] and [second].
     *
     * Used to call the host's own JSON helper (`JsonUtils.c(String, Type)`) so a synthesised DTO is
     * rebuilt by the very parser the host uses, instead of a second parser we would have to keep in
     * sync with the host's type adapters.
     */
    fun invokeStatic2(cls: Class<*>?, name: String, first: Any?, second: Any?): Any? {
        if (cls == null) return null
        for (owner in hierarchyOf(cls)) {
            for (method in runCatching { owner.declaredMethods }.getOrNull().orEmpty()) {
                if (method.name != name || method.parameterTypes.size != 2) continue
                if (!Modifier.isStatic(method.modifiers)) continue
                if (!method.parameterTypes[0].isInstance(first)) continue
                if (!method.parameterTypes[1].isInstance(second)) continue
                return runCatching {
                    method.isAccessible = true
                    method.invoke(null, first, second)
                }.getOrNull()
            }
        }
        return null
    }

    /** Invokes a two-argument instance method whose parameter types accept [first] and [second]. */
    fun invoke2(target: Any?, name: String, first: Any?, second: Any?): Any? {
        if (target == null) return null
        for (owner in hierarchyOf(target.javaClass)) {
            for (method in runCatching { owner.declaredMethods }.getOrNull().orEmpty()) {
                if (method.name != name || method.parameterTypes.size != 2) continue
                if (!method.parameterTypes[0].isInstance(first)) continue
                if (!method.parameterTypes[1].isInstance(second)) continue
                return runCatching {
                    method.isAccessible = true
                    method.invoke(target, first, second)
                }.getOrNull()
            }
        }
        return null
    }

    /**
     * Builds a fresh instance of [cls] the cheapest way that works: the no-argument constructor when the
     * host kept one, otherwise a single-argument constructor fed from [candidates] (exact type match).
     */
    fun newInstance(cls: Class<*>?, vararg candidates: Pair<Class<*>, Any?>): Any? {
        if (cls == null) return null
        runCatching { cls.getDeclaredConstructor().also { it.isAccessible = true }.newInstance() }
            .getOrNull()
            ?.let { return it }
        for ((type, value) in candidates) {
            if (value == null || !type.isInstance(value)) continue
            val instance = runCatching {
                cls.getDeclaredConstructor(type).also { it.isAccessible = true }.newInstance(value)
            }.getOrNull()
            if (instance != null) return instance
        }
        return null
    }

    /**
     * Builds a fresh instance from an exact constructor shape, allowing `null` arguments.
     *
     * Host rows such as `androidx.preference.SeekBarPreference` only expose `(Context, AttributeSet)`
     * constructors, and the `AttributeSet` must be `null`; [newInstance] deliberately refuses null
     * candidates, so this is the shape for that case.
     */
    fun newInstanceArgs(cls: Class<*>?, vararg args: Pair<Class<*>, Any?>): Any? {
        if (cls == null) return null
        runCatching { cls.getDeclaredConstructor().also { it.isAccessible = true }.newInstance() }
            .getOrNull()
            ?.let { return it }
        val types = args.map { it.first }.toTypedArray()
        val constructor = runCatching {
            cls.getDeclaredConstructor(*types).also { it.isAccessible = true }
        }.getOrNull() ?: return null
        return runCatching { constructor.newInstance(*args.map { it.second }.toTypedArray()) }.getOrNull()
    }

    private fun coerce(value: Any?, type: Class<*>): Any? = when {
        value == null -> null
        type.isInstance(value) -> value
        value is Number && (type == Int::class.javaPrimitiveType || type == Integer::class.java) -> value.toInt()
        value is Number && (type == Long::class.javaPrimitiveType || type == java.lang.Long::class.java) -> value.toLong()
        value is Boolean && (type == Boolean::class.javaPrimitiveType || type == java.lang.Boolean::class.java) -> value
        type == String::class.java -> value.toString()
        else -> null
    }

    fun hierarchyOf(cls: Class<*>): Sequence<Class<*>> = hierarchyList(cls).asSequence()

    private val INT_PARAMS: Array<Class<*>> = arrayOf(Int::class.javaPrimitiveType!!)
    private const val HOST_PACKAGE_PREFIX = "com.oplus."
}
