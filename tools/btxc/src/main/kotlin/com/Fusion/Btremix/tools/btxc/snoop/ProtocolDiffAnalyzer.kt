package com.Fusion.Btremix.tools.btxc.snoop

import com.Fusion.Btremix.protocol.api.ChecksumRegistry
import com.Fusion.Btremix.protocol.api.ChecksumSpec

data class TimeSegmentSpec(
    val name: String,
    val startSec: Double,
    val endSec: Double,
) {
    companion object {
        fun parse(raw: String): TimeSegmentSpec {
            val eqIdx = raw.indexOf('=')
            require(eqIdx > 0 && eqIdx < raw.length - 1) {
                "Invalid --segment '$raw' (expected <name>=<startSec>..<endSec>)"
            }
            val name = raw.substring(0, eqIdx).trim()
            val rangePart = raw.substring(eqIdx + 1).trim()
            val dotsIdx = rangePart.indexOf("..")
            require(dotsIdx > 0 && dotsIdx < rangePart.length - 2) {
                "Invalid --segment range '$raw' (expected <name>=<startSec>..<endSec>)"
            }
            val start = rangePart.substring(0, dotsIdx).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid start time in --segment '$raw'")
            val end = rangePart.substring(dotsIdx + 2).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid end time in --segment '$raw'")
            require(end >= start) { "Segment end must be >= start in '$raw'" }
            return TimeSegmentSpec(name, start, end)
        }
    }
}

data class ChannelStats(
    val channel: String,
    val transportKind: AppTransportKind,
    val txCount: Int,
    val rxCount: Int,
    val minLength: Int,
    val maxLength: Int,
    val commonLengths: List<Int>,
    val attMtu: Int? = null,
)

enum class FieldRole {
    CONST,
    COUNTER,
    LENGTH_CANDIDATE,
    CHECKSUM_CANDIDATE,
    VARIABLE,
}

data class ChecksumCandidate(
    val algorithm: String,
    val widthBytes: Int,
    val endianness: String,
    val sliceStart: Int,
    val hitRate: Double,
    val hits: Int,
    val total: Int,
)

data class LengthCandidate(
    val offset: Int,
    val widthBytes: Int,
    val endianness: String,
    val overheadBytes: Int,
)

data class FrameClusterAnalysis(
    val channel: String,
    val direction: PacketDirection,
    val prefixHex: String,
    val frameCount: Int,
    val minLength: Int,
    val maxLength: Int,
    val byteRoles: List<FieldRole>,
    val lengthCandidates: List<LengthCandidate>,
    val checksumCandidates: List<ChecksumCandidate>,
    val sampleHex: String,
)

data class SegmentFrameSample(
    val segmentName: String,
    val frameIndex: Int,
    val timestampSec: Double,
    val hex: String,
)

data class SegmentDiffEntry(
    val channel: String,
    val direction: PacketDirection,
    val prefixHex: String,
    val variableOffsets: List<Int>,
    val samples: List<SegmentFrameSample>,
)

data class SnoopAnalysisReport(
    val totalAppFrames: Int,
    val macByHandle: Map<Int, String>,
    val channelStats: List<ChannelStats>,
    val clusters: List<FrameClusterAnalysis>,
    val segmentDiffs: List<SegmentDiffEntry>,
)

/**
 * Heuristic protocol structure analyzer & multi-segment action diff engine.
 */
object ProtocolDiffAnalyzer {
    private data class ChecksumProbe(
        val label: String,
        val spec: ChecksumSpec,
        val widthBytes: Int,
    )

    private val CHECKSUM_PROBES = listOf(
        ChecksumProbe("sum8", ChecksumSpec("sum8", width = 8), 1),
        ChecksumProbe("xor8", ChecksumSpec("xor8", width = 8), 1),
        ChecksumProbe("crc8(poly=0x07,init=0x00)", ChecksumSpec("crc", width = 8, polynomial = 0x07, initial = 0x00), 1),
        ChecksumProbe("crc8(poly=0x07,init=0xff)", ChecksumSpec("crc", width = 8, polynomial = 0x07, initial = 0xFF), 1),
        ChecksumProbe("crc8(poly=0x31,init=0xff)", ChecksumSpec("crc", width = 8, polynomial = 0x31, initial = 0xFF), 1),
        ChecksumProbe(
            "crc16-ccitt-false(0x1021,init=0xffff)",
            ChecksumSpec("crc", width = 16, polynomial = 0x1021, initial = 0xFFFF, xorOut = 0x0000, reflectIn = false, reflectOut = false),
            2,
        ),
        ChecksumProbe(
            "crc16-xmodem(0x1021,init=0x0000)",
            ChecksumSpec("crc", width = 16, polynomial = 0x1021, initial = 0x0000, xorOut = 0x0000, reflectIn = false, reflectOut = false),
            2,
        ),
        ChecksumProbe(
            "crc16-modbus(0x8005,init=0xffff,reflected)",
            ChecksumSpec("crc", width = 16, polynomial = 0x8005, initial = 0xFFFF, xorOut = 0x0000, reflectIn = true, reflectOut = true),
            2,
        ),
    )

    fun analyze(
        trace: DecodedSnoopTrace,
        segments: List<TimeSegmentSpec> = emptyList(),
    ): SnoopAnalysisReport {
        val frames = trace.frames
        val stats = frames.groupBy { it.channel }.entries.sortedBy { it.key }.map { (channel, chFrames) ->
            val lengths = chFrames.map { it.payload.size }
            val topLengths = lengths.groupingBy { it }.eachCount().entries
                .sortedByDescending { it.value }
                .take(4)
                .map { it.key }
            val mtu = chFrames.firstNotNullOfOrNull { trace.attMtuByHandle[it.handle] }
            ChannelStats(
                channel = channel,
                transportKind = chFrames.first().transportKind,
                txCount = chFrames.count { it.direction == PacketDirection.TX },
                rxCount = chFrames.count { it.direction == PacketDirection.RX },
                minLength = lengths.minOrNull() ?: 0,
                maxLength = lengths.maxOrNull() ?: 0,
                commonLengths = topLengths,
                attMtu = mtu,
            )
        }

        val clusters = analyzeClusters(frames)
        val diffs = analyzeSegments(frames, segments)
        return SnoopAnalysisReport(
            totalAppFrames = frames.size,
            macByHandle = trace.macByHandle,
            channelStats = stats,
            clusters = clusters,
            segmentDiffs = diffs,
        )
    }

    private fun analyzeClusters(frames: List<DecodedAppFrame>): List<FrameClusterAnalysis> {
        val grouped = frames.groupBy { frame ->
            val prefixLen = minOf(2, frame.payload.size)
            val prefix = frame.payload.copyOfRange(0, prefixLen).toHex()
            Triple(frame.channel, frame.direction, prefix)
        }
        return grouped.entries.sortedWith(
            compareBy({ it.key.first }, { it.key.second.name }, { it.key.third }),
        ).map { (key, clusterFrames) ->
            val payloads = clusterFrames.map { it.payload }
            val minLen = payloads.minOf { it.size }
            val maxLen = payloads.maxOf { it.size }
            val roles = MutableList(minLen) { FieldRole.VARIABLE }

            for (pos in 0 until minLen) {
                val col = payloads.map { it[pos].toInt() and 0xFF }
                when {
                    col.distinct().size == 1 -> roles[pos] = FieldRole.CONST
                    clusterFrames.size >= 2 && isCounterColumn(col) -> roles[pos] = FieldRole.COUNTER
                }
            }

            val lengthCandidates = detectLengthCandidates(payloads, minLen)
            lengthCandidates.forEach { cand ->
                for (i in cand.offset until minOf(minLen, cand.offset + cand.widthBytes)) {
                    if (roles[i] == FieldRole.VARIABLE || roles[i] == FieldRole.CONST) {
                        roles[i] = FieldRole.LENGTH_CANDIDATE
                    }
                }
            }

            val checksumCandidates = detectChecksums(payloads, minLen)
            checksumCandidates.firstOrNull()?.let { best ->
                for (i in (minLen - best.widthBytes) until minLen) {
                    if (i >= 0) roles[i] = FieldRole.CHECKSUM_CANDIDATE
                }
            }

            FrameClusterAnalysis(
                channel = key.first,
                direction = key.second,
                prefixHex = key.third,
                frameCount = clusterFrames.size,
                minLength = minLen,
                maxLength = maxLen,
                byteRoles = roles,
                lengthCandidates = lengthCandidates,
                checksumCandidates = checksumCandidates,
                sampleHex = payloads.first().toHex(),
            )
        }
    }

    private fun isCounterColumn(values: List<Int>): Boolean {
        if (values.size < 2) return false
        val incMatches = values.zipWithNext().count { (a, b) -> ((a + 1) and 0xFF) == b }
        if (incMatches == values.size - 1) return true
        val distinct = values.distinct()
        if (distinct.size == 2 && values.zipWithNext().all { (a, b) -> a != b }) return true
        return false
    }

    private fun detectLengthCandidates(payloads: List<ByteArray>, minLen: Int): List<LengthCandidate> {
        if (payloads.isEmpty() || minLen < 2) return emptyList()
        val hasLengthVariation = payloads.map { it.size }.distinct().size > 1
        val out = mutableListOf<LengthCandidate>()
        for (offset in 0 until minLen) {
            // 1-byte length candidate
            val k1 = payloads[0].size - (payloads[0][offset].toInt() and 0xFF)
            if (k1 in 1..12 && payloads.all { (it[offset].toInt() and 0xFF) == it.size - k1 }) {
                if (hasLengthVariation || offset in 1..4) {
                    out += LengthCandidate(offset, 1, "single", k1)
                }
            }
            // 2-byte LE/BE length candidates
            if (offset + 1 < minLen) {
                val le0 = (payloads[0][offset].toInt() and 0xFF) or ((payloads[0][offset + 1].toInt() and 0xFF) shl 8)
                val kLe = payloads[0].size - le0
                if (kLe in 1..12 && payloads.all {
                        val v = (it[offset].toInt() and 0xFF) or ((it[offset + 1].toInt() and 0xFF) shl 8)
                        v == it.size - kLe
                    }
                ) {
                    if (hasLengthVariation || le0 < 256) {
                        out += LengthCandidate(offset, 2, "little", kLe)
                    }
                }
                val be0 = ((payloads[0][offset].toInt() and 0xFF) shl 8) or (payloads[0][offset + 1].toInt() and 0xFF)
                val kBe = payloads[0].size - be0
                if (kBe in 1..12 && payloads.all {
                        val v = ((it[offset].toInt() and 0xFF) shl 8) or (it[offset + 1].toInt() and 0xFF)
                        v == it.size - kBe
                    }
                ) {
                    if (hasLengthVariation || be0 < 256) {
                        out += LengthCandidate(offset, 2, "big", kBe)
                    }
                }
            }
        }
        return out
    }

    private fun detectChecksums(payloads: List<ByteArray>, minLen: Int): List<ChecksumCandidate> {
        if (payloads.isEmpty() || minLen < 3) return emptyList()
        val hits = mutableListOf<ChecksumCandidate>()
        for (probe in CHECKSUM_PROBES) {
            if (minLen <= probe.widthBytes + 1) continue
            val checksum = ChecksumRegistry.create(probe.spec)
            val maxSliceStart = minOf(3, minLen - probe.widthBytes - 1)
            for (sliceStart in 0..maxSliceStart) {
                if (probe.widthBytes == 1) {
                    var count = 0
                    for (frame in payloads) {
                        val data = frame.copyOfRange(sliceStart, frame.size - 1)
                        val expected = frame.last().toInt() and 0xFF
                        if ((checksum.calculate(data) and 0xFF) == expected) count++
                    }
                    val rate = count.toDouble() / payloads.size
                    if (rate >= 0.8) {
                        hits += ChecksumCandidate(probe.label, 1, "single", sliceStart, rate, count, payloads.size)
                    }
                } else {
                    for (endian in listOf("big", "little")) {
                        var count = 0
                        for (frame in payloads) {
                            val data = frame.copyOfRange(sliceStart, frame.size - 2)
                            val b0 = frame[frame.size - 2].toInt() and 0xFF
                            val b1 = frame[frame.size - 1].toInt() and 0xFF
                            val expected = if (endian == "big") (b0 shl 8) or b1 else b0 or (b1 shl 8)
                            if ((checksum.calculate(data) and 0xFFFF) == expected) count++
                        }
                        val rate = count.toDouble() / payloads.size
                        if (rate >= 0.8) {
                            hits += ChecksumCandidate(probe.label, 2, endian, sliceStart, rate, count, payloads.size)
                        }
                    }
                }
            }
        }
        return hits.sortedWith(
            compareByDescending<ChecksumCandidate> { it.hitRate }
                .thenByDescending { it.widthBytes }
                .thenBy { it.sliceStart },
        )
    }

    private fun analyzeSegments(
        frames: List<DecodedAppFrame>,
        segments: List<TimeSegmentSpec>,
    ): List<SegmentDiffEntry> {
        if (segments.size < 2) return emptyList()
        val perSegment = segments.map { seg ->
            seg to frames.filter { it.timestampSec in seg.startSec..seg.endSec }
        }
        val allTemplates = perSegment.flatMap { (_, segFrames) ->
            segFrames.map { frame ->
                val prefix = frame.payload.copyOfRange(0, minOf(2, frame.payload.size)).toHex()
                Triple(frame.channel, frame.direction, prefix)
            }
        }.distinct()

        val diffs = mutableListOf<SegmentDiffEntry>()
        for (template in allTemplates) {
            val matchedBySegment = perSegment.mapNotNull { (seg, segFrames) ->
                val match = segFrames.firstOrNull { frame ->
                    val prefix = frame.payload.copyOfRange(0, minOf(2, frame.payload.size)).toHex()
                    Triple(frame.channel, frame.direction, prefix) == template
                }
                match?.let { seg to it }
            }
            if (matchedBySegment.size < 2) continue
            val minLen = matchedBySegment.minOf { it.second.payload.size }
            val variableOffsets = (0 until minLen).filter { idx ->
                matchedBySegment.map { it.second.payload[idx].toInt() and 0xFF }.distinct().size > 1
            }
            if (variableOffsets.isEmpty()) continue
            diffs += SegmentDiffEntry(
                channel = template.first,
                direction = template.second,
                prefixHex = template.third,
                variableOffsets = variableOffsets,
                samples = matchedBySegment.map { (seg, frame) ->
                    SegmentFrameSample(
                        segmentName = seg.name,
                        frameIndex = frame.frameIndex,
                        timestampSec = frame.timestampSec,
                        hex = frame.payload.toHex(),
                    )
                },
            )
        }
        return diffs
    }
}

internal fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
