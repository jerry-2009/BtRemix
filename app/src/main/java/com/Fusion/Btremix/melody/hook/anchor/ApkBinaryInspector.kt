package com.Fusion.Btremix.melody.hook.anchor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Reads Android resource chunks without constructing host Resources or loading any host code. */
internal class ApkBinaryInspector(private val path: String) {
    private fun read(name: String) = ZipFile(path).use { zip ->
        val entry = requireNotNull(zip.getEntry(name))
        require(entry.size in 8..64L * 1024 * 1024)
        Binary(zip.getInputStream(entry).use { it.readBytes() })
    }

    private class Binary(val bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun int(p: Int) = buffer.getInt(p)
        fun short(p: Int) = buffer.getShort(p).toInt() and 65535
        fun byte(p: Int) = bytes[p].toInt() and 255

        fun children(parent: Int, visit: (Int, Int) -> Unit) {
            val end = parent + int(parent + 4)
            require(end in parent + 8..bytes.size)
            var p = parent + short(parent + 2)
            require(p in parent + 8..end)
            while (p < end) {
                val size = int(p + 4)
                require(size in 8..end - p && short(p + 2) in 8..size)
                visit(short(p), p)
                p += size
            }
        }

        fun string(pool: Int, index: Int): String {
            require(short(pool) == 1 && index in 0 until int(pool + 8))
            var p = pool + int(pool + 20) + int(pool + short(pool + 2) + index * 4)
            fun length8(): Int {
                val first = byte(p++)
                return if (first < 128) first else (first and 127) * 256 + byte(p++)
            }
            if (int(pool + 16) and 256 != 0) {
                length8()
                val length = length8()
                return String(bytes, p, length, Charsets.UTF_8)
            }
            var length = short(p)
            p += 2
            if (length >= 32768) {
                length = (length and 32767) * 65536 + short(p)
                p += 2
            }
            return String(bytes, p, length * 2, Charsets.UTF_16LE)
        }
    }

    private val components by lazy {
        with(read("AndroidManifest.xml")) {
            val result = mutableMapOf<String, MutableSet<String>>()
            var pool = 0
            var pkg = ""
            var receiver: String? = null
            children(0) { kind, p ->
                if (kind == 1) pool = p
                if (kind != 0x102 && kind != 0x103) return@children
                val tag = string(pool, int(p + 20))
                if (kind == 0x103) {
                    if (tag == "receiver") receiver = null
                    return@children
                }
                val attrs = mutableMapOf<String, String>()
                repeat(short(p + 28)) {
                    val a = p + 16 + short(p + 24) + it * short(p + 26)
                    if (byte(a + 15) == 3) attrs[string(pool, int(a + 4))] = string(pool, int(a + 16))
                }
                if (tag == "manifest") pkg = attrs["package"].orEmpty()
                val name = attrs["name"] ?: return@children
                val full = when {
                    name.startsWith('.') -> pkg + name
                    '.' !in name -> "$pkg.$name"
                    else -> name
                }
                when (tag) {
                    "provider" -> attrs["authorities"]?.split(';')?.forEach {
                        result.getOrPut("provider:$it") { mutableSetOf() }.add(full)
                    }
                    "receiver" -> receiver = full
                    "action" -> receiver?.let { result.getOrPut("receiver:$name") { mutableSetOf() }.add(it) }
                }
            }
            result
        }
    }

    fun component(key: String) = components[key]?.singleOrNull()

    fun resolveResourceId(type: String, name: String): Int? = runCatching {
        with(read("resources.arsc")) {
            val ids = mutableSetOf<Int>()
            children(0) { kind, pkg ->
                if (kind != 0x200) return@children
                val types = pkg + int(pkg + 268)
                val keys = pkg + int(pkg + 276)
                val offset = if (short(pkg + 2) >= 288) int(pkg + 284) else 0
                children(pkg) typeChunk@{ tag, p ->
                    if (tag != 0x201) return@typeChunk
                    val id = byte(p + 8)
                    if (string(types, id - 1) != type) return@typeChunk
                    val flags = byte(p + 9)
                    val table = p + short(p + 2)
                    val entries = p + int(p + 16)
                    val count = int(p + 12)
                    require(count in 0..65536)
                    repeat(count) { i ->
                        val sparse = flags and 1 != 0
                        val index = if (sparse) short(table + i * 4) else i
                        val delta = when {
                            sparse -> short(table + i * 4 + 2) * 4
                            flags and 2 != 0 -> short(table + i * 2).takeUnless { it == 65535 }?.times(4)
                            else -> int(table + i * 4).takeUnless { it == -1 }
                        } ?: return@repeat
                        val entry = entries + delta
                        val key = if (short(entry + 2) and 8 != 0) short(entry) else int(entry + 4)
                        if (string(keys, key) == name) {
                            ids += (int(pkg + 8) shl 24) or ((id + offset) shl 16) or index
                        }
                    }
                }
            }
            ids.singleOrNull()
        }
    }.getOrNull()
}
