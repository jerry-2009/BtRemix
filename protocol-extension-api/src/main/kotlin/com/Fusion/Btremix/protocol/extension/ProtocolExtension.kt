package com.Fusion.Btremix.protocol.extension

import kotlin.time.Duration

/** Stable failure boundary crossing from a host extension invocation back into the script runtime. */
open class ProtocolExtensionException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Compatibility contract for first-party protocol extensions.
 *
 * Version 1 defines only bounded byte transforms and controlled protocol I/O. Extensions are
 * compiled into the application and registered explicitly by the composition root. A `.dcpkg`
 * may name an extension, API version and entry, but it never carries executable code.
 *
 * Compatibility rules:
 * - additive methods and result types require a new [CURRENT_API_VERSION];
 * - a v1 implementation keeps the same ID and entry semantics;
 * - definitions may require only a registered implementation with exactly the declared version;
 * - future API versions are rejected before [create] is called.
 */
interface ProtocolExtension {
    /** Stable, vendor-neutral or vendor-isolated identifier referenced by a Definition manifest. */
    val id: String

    /** API contract implemented by this extension. */
    val apiVersion: Int

    /** All API contract versions supported by this extension implementation. */
    val supportedApiVersions: Set<Int>
        get() = setOf(apiVersion)

    /** Entries this extension implements. Definitions may not invent arbitrary entry names. */
    val entries: Set<String>

    /** Creates one session-scoped instance. The runtime owns and closes every instance. */
    fun create(runtime: ExtensionRuntime): ProtocolExtensionInstance

    companion object {
        const val API_VERSION_1: Int = 1
        const val API_VERSION_2: Int = 2
        const val CURRENT_API_VERSION: Int = API_VERSION_2
    }
}

/** Structured, vendor-neutral values passed between packages and first-party extensions. */
sealed interface ExtensionValue {
    data class Bool(val value: Boolean) : ExtensionValue
    data class Int64(val value: Long) : ExtensionValue
    data class Float64(val value: Double) : ExtensionValue
    data class Text(val value: String) : ExtensionValue
    data class Bytes(val value: ByteArray) : ExtensionValue {
        override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)
        override fun hashCode(): Int = value.contentHashCode()
    }
    data class ListVal(val value: List<ExtensionValue>) : ExtensionValue
    data class MapVal(val value: Map<String, ExtensionValue>) : ExtensionValue
}

/** Selects where a [SessionFrameTransform] operates relative to framing. */
enum class TransformScope {
    PACKET_PAYLOAD,
    ENCRYPTED_SPAN,
}

/** Defensive-copy context passed to [SessionFrameTransform] hooks. */
data class FrameTransformContext(
    val channel: String,
    val command: Int,
    val sequence: Int?,
    val headers: Map<String, Int>,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is FrameTransformContext &&
        channel == other.channel &&
        command == other.command &&
        sequence == other.sequence &&
        headers == other.headers &&
        bytes.contentEquals(other.bytes)

    override fun hashCode(): Int {
        var result = channel.hashCode()
        result = 31 * result + command
        result = 31 * result + (sequence ?: 0)
        result = 31 * result + headers.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/** Session-scoped frame cipher/transform installed by a v2 extension invocation. */
interface SessionFrameTransform : AutoCloseable {
    val scope: TransformScope get() = TransformScope.PACKET_PAYLOAD
    fun onOutbound(context: FrameTransformContext): ByteArray? = null
    fun onInbound(context: FrameTransformContext): ByteArray? = null
    override fun close() = Unit
}

/**
 * Pure-Kotlin host services available while one extension instance is created.
 *
 * This deliberately contains no session, transport, Android Context, Bluetooth handle, UI or
 * lifecycle object.
 */
data class ExtensionRuntime(
    val apiVersion: Int = ProtocolExtension.CURRENT_API_VERSION,
    val config: Map<String, ExtensionValue> = emptyMap(),
    val deviceHints: Map<String, ExtensionValue> = emptyMap(),
)

/** One execution artifact owned by a host session. */
interface ProtocolExtensionInstance : AutoCloseable {
    /**
     * Executes one declared entry.
     *
     * [input] and every I/O payload are defensive copies. The host enforces timeout and byte
     * limits around this call; extensions must not start independent connection ownership.
     */
    suspend fun execute(
        entry: String,
        input: ByteArray,
        io: ControlledProtocolIo,
    ): ExtensionResult

    /** Called once when the host session closes. Default implementations need no cleanup. */
    override fun close() = Unit
}

/** Bounded result of one extension invocation. */
sealed interface ExtensionResult {
    /** Optional transformed bytes, structured values, and session cipher returned to the host. */
    data class Success(
        val output: ByteArray = byteArrayOf(),
        val values: Map<String, ExtensionValue> = emptyMap(),
        val frameTransform: SessionFrameTransform? = null,
    ) : ExtensionResult {
        override fun equals(other: Any?): Boolean =
            other is Success &&
                output.contentEquals(other.output) &&
                values == other.values &&
                frameTransform == other.frameTransform

        override fun hashCode(): Int {
            var result = output.contentHashCode()
            result = 31 * result + values.hashCode()
            result = 31 * result + (frameTransform?.hashCode() ?: 0)
            return result
        }
    }

    /** Describable failure; the host converts this to a session-visible runtime error. */
    data class Failure(
        val code: String,
        val message: String,
        val cause: Throwable? = null,
        val errorCode: Int? = null,
        val details: Map<String, ExtensionValue> = emptyMap(),
    ) : ExtensionResult {
        init {
            require(code.isNotBlank()) { "Extension failure code must not be blank" }
            require(message.isNotBlank()) { "Extension failure message must not be blank" }
        }
    }
}

/** Read-only view of Definition endpoint names granted to an extension. */
interface ControlledProtocolIo {
    val endpoints: Set<String>

    /** Sends already-encoded bytes through the session's serialized write path. */
    suspend fun send(bytes: ByteArray)

    /**
     * Sends one declared endpoint with an optional payload override.
     *
     * The host, not the extension, selects framing, writes the transport and owns retries.
     */
    suspend fun send(endpoint: String, payload: ByteArray? = null)

    /** Executes one declared request/response endpoint with bounded host-owned matching. */
    suspend fun request(request: ExtensionRequest): ExtensionResponse

    /** Waits for one data-only inbound frame selected by a host-owned matcher. */
    suspend fun waitFor(matcher: ExtensionFrameMatcher, timeout: Duration): ExtensionFrame
}

/** One controlled request; endpoint names cannot escape `protocol.transactions`. */
data class ExtensionRequest(
    val endpoint: String,
    val payload: ByteArray? = null,
    val timeout: Duration? = null,
    val retries: Int? = null,
) {
    init {
        require(endpoint.isNotBlank()) { "Extension request endpoint must not be blank" }
        require(timeout == null || timeout.isPositive()) { "Extension timeout must be positive" }
        require(retries == null || retries >= 0) { "Extension retries cannot be negative" }
    }
}

/** Decoded response returned through controlled I/O. */
data class ExtensionResponse(
    val command: Int,
    val sequence: Int?,
    val payload: ByteArray,
)

/** Data-only inbound matcher; it cannot reference lifecycle or transport state. */
data class ExtensionFrameMatcher(
    val command: Int? = null,
    val sequence: Int? = null,
    val payloadPrefix: ByteArray = byteArrayOf(),
    val payloadTypes: Set<Int> = emptySet(),
)

/** Decoded inbound frame returned through controlled I/O. */
data class ExtensionFrame(
    val command: Int,
    val sequence: Int?,
    val payload: ByteArray,
)
