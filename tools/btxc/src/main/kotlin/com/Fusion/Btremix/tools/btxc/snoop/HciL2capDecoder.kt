package com.Fusion.Btremix.tools.btxc.snoop

import java.io.ByteArrayOutputStream

enum class AppTransportKind {
    ATT,
    RFCOMM,
    L2CAP_COC,
}

data class DecodedAppFrame(
    val frameIndex: Int,
    val timestampSec: Double,
    val handle: Int,
    val mac: String?,
    val channel: String,
    val transportKind: AppTransportKind,
    val direction: PacketDirection,
    val attOpcode: Int? = null,
    val payload: ByteArray,
)

data class DecodedSnoopTrace(
    val frames: List<DecodedAppFrame>,
    val macByHandle: Map<Int, String>,
    val attMtuByHandle: Map<Int, Int>,
)

/**
 * Pure-JVM HCI ACL reassembly and L2CAP/ATT/RFCOMM/LE-CoC decoder.
 */
object HciL2capDecoder {
    private const val CID_CLASSIC_SIGNALING = 0x0001
    private const val CID_ATT = 0x0004
    private const val CID_LE_SIGNALING = 0x0005
    private const val PSM_RFCOMM = 0x0003

    private data class PendingChannelReq(val psm: Int, val scid: Int, val isLeCoc: Boolean)

    private class AclAssembly {
        val buffer = ByteArrayOutputStream()
        var expectedL2capBytes: Int = -1

        fun reset() {
            buffer.reset()
            expectedL2capBytes = -1
        }
    }

    fun decode(
        packets: List<BtsnoopPacket>,
        macFilter: String? = null,
        channelFilter: String? = null,
    ): DecodedSnoopTrace {
        val normalizedMac = macFilter?.let(::normalizeMac)
        val macByHandle = linkedMapOf<Int, String>()
        val attMtuByHandle = linkedMapOf<Int, Int>()
        val aclBuffers = mutableMapOf<Pair<Int, PacketDirection>, AclAssembly>()
        val pendingSig = mutableMapOf<Triple<Int, PacketDirection, Int>, PendingChannelReq>()
        val dynamicChannels = mutableMapOf<Triple<Int, PacketDirection, Int>, Pair<Int, Boolean>>()
        val leCocSdu = mutableMapOf<Triple<Int, PacketDirection, Int>, Pair<Int, ByteArrayOutputStream>>()
        val pendingAttReadHandle = mutableMapOf<Pair<Int, PacketDirection>, Int>()
        val rfcommPartial = mutableMapOf<Triple<Int, PacketDirection, Int>, Unit>() // placeholder for handle cleanup

        val frames = mutableListOf<DecodedAppFrame>()

        fun cleanupHandle(handle: Int) {
            aclBuffers.keys.removeIf { it.first == handle }
            pendingSig.keys.removeIf { it.first == handle }
            dynamicChannels.keys.removeIf { it.first == handle }
            leCocSdu.keys.removeIf { it.first == handle }
            pendingAttReadHandle.keys.removeIf { it.first == handle }
            rfcommPartial.keys.removeIf { it.first == handle }
        }

        for (packet in packets) {
            when (packet.hciType) {
                HciPacketType.EVT -> handleHciEvent(packet.payload, macByHandle, ::cleanupHandle)
                HciPacketType.ACL -> {
                    val raw = packet.payload
                    if (raw.size < 4) continue
                    val hdr = u16Le(raw, 0)
                    val handle = hdr and 0x0FFF
                    val pb = (hdr ushr 12) and 0x03
                    val aclLen = u16Le(raw, 2)
                    if (4 + aclLen > raw.size) continue
                    val frag = raw.copyOfRange(4, 4 + aclLen)

                    val assembly = aclBuffers.getOrPut(handle to packet.direction) { AclAssembly() }
                    when (pb) {
                        0x00, 0x02 -> {
                            assembly.reset()
                            assembly.buffer.write(frag)
                        }
                        0x01 -> {
                            if (assembly.buffer.size() == 0) continue
                            assembly.buffer.write(frag)
                        }
                        else -> continue
                    }

                    val accumulated = assembly.buffer.toByteArray()
                    if (accumulated.size < 4) continue
                    val l2capLen = u16Le(accumulated, 0)
                    val cid = u16Le(accumulated, 2)
                    if (accumulated.size < 4 + l2capLen) continue
                    val l2capPayload = accumulated.copyOfRange(4, 4 + l2capLen)
                    assembly.reset()

                    when (cid) {
                        CID_CLASSIC_SIGNALING -> handleClassicSignaling(
                            handle, packet.direction, l2capPayload, pendingSig, dynamicChannels,
                        )
                        CID_LE_SIGNALING -> handleLeSignaling(
                            handle, packet.direction, l2capPayload, pendingSig, dynamicChannels,
                        )
                        CID_ATT -> {
                            val app = handleAtt(
                                packet, handle, macByHandle[handle], l2capPayload, attMtuByHandle, pendingAttReadHandle,
                            )
                            if (app != null && matchesFilters(app, normalizedMac, channelFilter)) {
                                frames += app
                            }
                        }
                        else -> {
                            val mapping = dynamicChannels[Triple(handle, packet.direction, cid)]
                            if (mapping != null) {
                                val (psm, isLeCoc) = mapping
                                if (!isLeCoc && psm == PSM_RFCOMM) {
                                    val app = handleRfcomm(packet, handle, macByHandle[handle], l2capPayload)
                                    if (app != null && matchesFilters(app, normalizedMac, channelFilter)) {
                                        frames += app
                                    }
                                } else {
                                    val app = handleLeCoc(
                                        packet, handle, macByHandle[handle], cid, psm, l2capPayload, leCocSdu,
                                    )
                                    if (app != null && matchesFilters(app, normalizedMac, channelFilter)) {
                                        frames += app
                                    }
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }
        }

        return DecodedSnoopTrace(
            frames = frames,
            macByHandle = macByHandle.toMap(),
            attMtuByHandle = attMtuByHandle.toMap(),
        )
    }

    private fun handleHciEvent(
        evt: ByteArray,
        macByHandle: MutableMap<Int, String>,
        onDisconnect: (Int) -> Unit,
    ) {
        if (evt.size < 2) return
        val code = evt[0].toInt() and 0xFF
        val paramLen = evt[1].toInt() and 0xFF
        if (2 + paramLen > evt.size) return
        val params = evt.copyOfRange(2, 2 + paramLen)
        when (code) {
            0x03 -> { // Connection Complete
                if (params.size >= 11 && params[0].toInt() == 0) {
                    val handle = u16Le(params, 1) and 0x0FFF
                    macByHandle[handle] = formatLeMac(params, 3)
                }
            }
            0x05 -> { // Disconnection Complete
                if (params.size >= 4 && params[0].toInt() == 0) {
                    val handle = u16Le(params, 1) and 0x0FFF
                    onDisconnect(handle)
                }
            }
            0x3E -> { // LE Meta Event
                if (params.isEmpty()) return
                val subevent = params[0].toInt() and 0xFF
                if ((subevent == 0x01 || subevent == 0x0A) && params.size >= 12 && params[1].toInt() == 0) {
                    val handle = u16Le(params, 2) and 0x0FFF
                    macByHandle[handle] = formatLeMac(params, 6)
                }
            }
        }
    }

    private fun handleClassicSignaling(
        handle: Int,
        direction: PacketDirection,
        payload: ByteArray,
        pendingSig: MutableMap<Triple<Int, PacketDirection, Int>, PendingChannelReq>,
        dynamicChannels: MutableMap<Triple<Int, PacketDirection, Int>, Pair<Int, Boolean>>,
    ) {
        var pos = 0
        while (pos + 4 <= payload.size) {
            val code = payload[pos].toInt() and 0xFF
            val id = payload[pos + 1].toInt() and 0xFF
            val len = u16Le(payload, pos + 2)
            pos += 4
            if (pos + len > payload.size) break
            when (code) {
                0x02 -> if (len >= 4) { // Connection Request: [PSM(2), SCID(2)]
                    val psm = u16Le(payload, pos)
                    val scid = u16Le(payload, pos + 2)
                    pendingSig[Triple(handle, direction, id)] = PendingChannelReq(psm, scid, isLeCoc = false)
                }
                0x03 -> if (len >= 8) { // Connection Response: [DCID(2), SCID(2), Result(2), Status(2)]
                    val dcid = u16Le(payload, pos)
                    val scid = u16Le(payload, pos + 2)
                    val result = u16Le(payload, pos + 4)
                    val reqDir = opposite(direction)
                    val req = pendingSig.remove(Triple(handle, reqDir, id))
                    if (result == 0 && req != null && req.scid == scid) {
                        // Data flowing in `reqDir` targets peer's DCID; data flowing in `direction` targets initiator's SCID.
                        dynamicChannels[Triple(handle, reqDir, dcid)] = req.psm to false
                        dynamicChannels[Triple(handle, direction, scid)] = req.psm to false
                    }
                }
                0x06 -> if (len >= 4) { // Disconnection Request: [DCID(2), SCID(2)]
                    val dcid = u16Le(payload, pos)
                    val scid = u16Le(payload, pos + 2)
                    dynamicChannels.remove(Triple(handle, direction, dcid))
                    dynamicChannels.remove(Triple(handle, opposite(direction), scid))
                }
            }
            pos += len
        }
    }

    private fun handleLeSignaling(
        handle: Int,
        direction: PacketDirection,
        payload: ByteArray,
        pendingSig: MutableMap<Triple<Int, PacketDirection, Int>, PendingChannelReq>,
        dynamicChannels: MutableMap<Triple<Int, PacketDirection, Int>, Pair<Int, Boolean>>,
    ) {
        if (payload.size < 4) return
        val code = payload[0].toInt() and 0xFF
        val id = payload[1].toInt() and 0xFF
        val len = u16Le(payload, 2)
        if (4 + len > payload.size) return
        val pos = 4
        when (code) {
            0x14 -> if (len >= 10) { // LE Credit Based Connection Req: [LE_PSM(2), SCID(2), ...]
                val lePsm = u16Le(payload, pos)
                val scid = u16Le(payload, pos + 2)
                pendingSig[Triple(handle, direction, id)] = PendingChannelReq(lePsm, scid, isLeCoc = true)
            }
            0x15 -> if (len >= 10) { // LE Credit Based Connection Rsp: [DCID(2), MTU(2), MPS(2), Credits(2), Result(2)]
                val dcid = u16Le(payload, pos)
                val result = u16Le(payload, pos + 8)
                val reqDir = opposite(direction)
                val req = pendingSig.remove(Triple(handle, reqDir, id))
                if (result == 0 && req != null) {
                    dynamicChannels[Triple(handle, reqDir, dcid)] = req.psm to true
                    dynamicChannels[Triple(handle, direction, req.scid)] = req.psm to true
                }
            }
        }
    }

    private fun handleAtt(
        packet: BtsnoopPacket,
        handle: Int,
        mac: String?,
        att: ByteArray,
        attMtuByHandle: MutableMap<Int, Int>,
        pendingAttReadHandle: MutableMap<Pair<Int, PacketDirection>, Int>,
    ): DecodedAppFrame? {
        if (att.isEmpty()) return null
        val opcode = att[0].toInt() and 0xFF
        return when (opcode) {
            0x02, 0x03 -> { // Exchange MTU Req / Rsp
                if (att.size >= 3) {
                    val mtu = u16Le(att, 1)
                    attMtuByHandle[handle] = if (opcode == 0x03) minOf(attMtuByHandle[handle] ?: mtu, mtu) else mtu
                }
                null
            }
            0x0A -> { // Read Request
                if (att.size >= 3) {
                    pendingAttReadHandle[handle to opposite(packet.direction)] = u16Le(att, 1)
                }
                null
            }
            0x0B -> { // Read Response
                val attHandle = pendingAttReadHandle.remove(handle to packet.direction) ?: return null
                DecodedAppFrame(
                    frameIndex = packet.frameIndex,
                    timestampSec = packet.timestampSec,
                    handle = handle,
                    mac = mac,
                    channel = formatAttChannel(attHandle),
                    transportKind = AppTransportKind.ATT,
                    direction = packet.direction,
                    attOpcode = opcode,
                    payload = att.copyOfRange(1, att.size),
                )
            }
            0x12, 0x52, 0x1B, 0x1D -> { // Write Req, Write Cmd, Notification, Indication
                if (att.size < 3) return null
                val attHandle = u16Le(att, 1)
                DecodedAppFrame(
                    frameIndex = packet.frameIndex,
                    timestampSec = packet.timestampSec,
                    handle = handle,
                    mac = mac,
                    channel = formatAttChannel(attHandle),
                    transportKind = AppTransportKind.ATT,
                    direction = packet.direction,
                    attOpcode = opcode,
                    payload = att.copyOfRange(3, att.size),
                )
            }
            else -> null
        }
    }

    private fun handleRfcomm(
        packet: BtsnoopPacket,
        handle: Int,
        mac: String?,
        rfcomm: ByteArray,
    ): DecodedAppFrame? {
        if (rfcomm.size < 4) return null
        val address = rfcomm[0].toInt() and 0xFF
        val dlci = (address ushr 2) and 0x3F
        if (dlci == 0) return null // RFCOMM multiplexer control channel
        val control = rfcomm[1].toInt() and 0xFF
        val frameType = control and 0xEF
        if (frameType != 0xEF) return null // Only UIH frames carry user payload
        val pf = (control and 0x10) != 0

        val lenByte0 = rfcomm[2].toInt() and 0xFF
        var headerLen = 3
        val infoLen = if ((lenByte0 and 0x01) != 0) {
            lenByte0 ushr 1
        } else {
            if (rfcomm.size < 5) return null
            val lenByte1 = rfcomm[3].toInt() and 0xFF
            headerLen = 4
            (lenByte0 ushr 1) or (lenByte1 shl 7)
        }
        if (pf) headerLen += 1 // 1-byte credit field precedes UIH info when P/F=1 on DLCI!=0
        if (infoLen == 0 || headerLen + infoLen + 1 > rfcomm.size) return null
        val serverChannel = dlci ushr 1
        return DecodedAppFrame(
            frameIndex = packet.frameIndex,
            timestampSec = packet.timestampSec,
            handle = handle,
            mac = mac,
            channel = "rfcomm:$serverChannel",
            transportKind = AppTransportKind.RFCOMM,
            direction = packet.direction,
            payload = rfcomm.copyOfRange(headerLen, headerLen + infoLen),
        )
    }

    private fun handleLeCoc(
        packet: BtsnoopPacket,
        handle: Int,
        mac: String?,
        cid: Int,
        psm: Int,
        kFrame: ByteArray,
        leCocSdu: MutableMap<Triple<Int, PacketDirection, Int>, Pair<Int, ByteArrayOutputStream>>,
    ): DecodedAppFrame? {
        val key = Triple(handle, packet.direction, cid)
        val existing = leCocSdu[key]
        val (expectedLen, stream) = if (existing == null) {
            if (kFrame.size < 2) return null
            val sduLen = u16Le(kFrame, 0)
            val bos = ByteArrayOutputStream()
            bos.write(kFrame, 2, kFrame.size - 2)
            (sduLen to bos).also { leCocSdu[key] = it }
        } else {
            existing.second.write(kFrame)
            existing
        }
        if (stream.size() < expectedLen) return null
        leCocSdu.remove(key)
        val sdu = stream.toByteArray().copyOfRange(0, expectedLen)
        return DecodedAppFrame(
            frameIndex = packet.frameIndex,
            timestampSec = packet.timestampSec,
            handle = handle,
            mac = mac,
            channel = formatL2capChannel(psm),
            transportKind = AppTransportKind.L2CAP_COC,
            direction = packet.direction,
            payload = sdu,
        )
    }

    private fun matchesFilters(
        frame: DecodedAppFrame,
        macFilter: String?,
        channelFilter: String?,
    ): Boolean {
        if (macFilter != null) {
            val frameMac = frame.mac?.let(::normalizeMac) ?: return false
            if (frameMac != macFilter) return false
        }
        if (channelFilter != null) {
            if (!channelMatches(frame.channel, channelFilter)) return false
        }
        return true
    }

    private fun channelMatches(actual: String, filter: String): Boolean {
        if (actual.equals(filter, ignoreCase = true)) return true
        val normActual = normalizeChannelToken(actual)
        val normFilter = normalizeChannelToken(filter)
        return normActual == normFilter
    }

    private fun normalizeChannelToken(raw: String): String {
        val trimmed = raw.trim().lowercase()
        val parts = trimmed.split(':', limit = 2)
        if (parts.size != 2) return trimmed
        val prefix = parts[0]
        val numStr = parts[1]
        val parsed = if (numStr.startsWith("0x")) {
            numStr.substring(2).toIntOrNull(16)
        } else {
            numStr.toIntOrNull(10)
        }
        return if (parsed != null) "$prefix:$parsed" else trimmed
    }

    private fun opposite(dir: PacketDirection): PacketDirection =
        if (dir == PacketDirection.TX) PacketDirection.RX else PacketDirection.TX

    private fun u16Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun formatLeMac(buf: ByteArray, offset: Int): String =
        (5 downTo 0).joinToString(":") { i -> "%02X".format(buf[offset + i].toInt() and 0xFF) }

    private fun normalizeMac(mac: String): String =
        mac.trim().uppercase().replace("-", ":")

    private fun formatAttChannel(attHandle: Int): String = "att:0x%04X".format(attHandle)

    private fun formatL2capChannel(psm: Int): String = "l2cap:0x%04X".format(psm)
}
