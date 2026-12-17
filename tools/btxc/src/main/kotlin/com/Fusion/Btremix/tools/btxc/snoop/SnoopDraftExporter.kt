package com.Fusion.Btremix.tools.btxc.snoop

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import java.nio.file.Files
import java.nio.file.Path

data class SnoopInspectOutputs(
    val reportMarkdown: Path,
    val reportJson: Path,
    val capturedFixture: Path,
    val draftDefinition: Path,
)

/**
 * Exports `snoop-report.{md,json}`, `fixtures/captured.btfixture.json5`, and `device.draft.btdsl.json5`.
 */
object SnoopDraftExporter {
    fun export(
        outDir: Path,
        sourceFile: Path,
        trace: DecodedSnoopTrace,
        analysis: SnoopAnalysisReport,
        segments: List<TimeSegmentSpec> = emptyList(),
    ): SnoopInspectOutputs {
        Files.createDirectories(outDir)
        val fixturesDir = Files.createDirectories(outDir.resolve("fixtures"))

        val mdPath = outDir.resolve("snoop-report.md")
        val jsonPath = outDir.resolve("snoop-report.json")
        val fixturePath = fixturesDir.resolve("captured.btfixture.json5")
        val draftPath = outDir.resolve("device.draft.btdsl.json5")

        Files.writeString(mdPath, renderMarkdown(sourceFile, trace, analysis))
        Files.writeString(jsonPath, renderJson(sourceFile, trace, analysis))
        Files.writeString(fixturePath, renderFixture(trace, segments))
        Files.writeString(draftPath, renderDraftDsl(trace, analysis))

        return SnoopInspectOutputs(
            reportMarkdown = mdPath,
            reportJson = jsonPath,
            capturedFixture = fixturePath,
            draftDefinition = draftPath,
        )
    }

    private fun renderMarkdown(
        sourceFile: Path,
        trace: DecodedSnoopTrace,
        analysis: SnoopAnalysisReport,
    ): String = buildString {
        appendLine("# BTSnoop Inspection Report")
        appendLine()
        appendLine("- Source: `${sourceFile.fileName}`")
        appendLine("- Decoded application frames: `${analysis.totalAppFrames}`")
        if (analysis.macByHandle.isNotEmpty()) {
            appendLine("- Observed handles: " + analysis.macByHandle.entries.joinToString { "0x%04X -> %s".format(it.key, it.value) })
        }
        appendLine()
        appendLine("## Channel Activity")
        appendLine("| Channel | Kind | TX | RX | Len Range | Common Lengths | ATT MTU |")
        appendLine("| :--- | :--- | ---: | ---: | :--- | :--- | ---: |")
        for (stat in analysis.channelStats) {
            appendLine(
                "| `${stat.channel}` | ${stat.transportKind} | ${stat.txCount} | ${stat.rxCount} | " +
                    "${stat.minLength}..${stat.maxLength} | ${stat.commonLengths.joinToString(",")} | ${stat.attMtu ?: "-"} |",
            )
        }

        if (analysis.clusters.isNotEmpty()) {
            appendLine()
            appendLine("## Heuristic Frame Analysis")
            for (c in analysis.clusters) {
                appendLine("### `${c.channel}` ${c.direction} (prefix `${c.prefixHex}`, count=${c.frameCount}, len=${c.minLength}..${c.maxLength})")
                appendLine("- Roles: `${c.byteRoles.joinToString(" ") { it.name.lowercase() }}`")
                if (c.lengthCandidates.isNotEmpty()) {
                    appendLine("- Length candidates: " + c.lengthCandidates.joinToString { "offset=${it.offset} width=${it.widthBytes} (${it.endianness}, overhead=${it.overheadBytes})" })
                }
                if (c.checksumCandidates.isNotEmpty()) {
                    val best = c.checksumCandidates.first()
                    appendLine("- Checksum hit: `${best.algorithm}` (${best.endianness}, sliceStart=${best.sliceStart}, hits=${best.hits}/${best.total})")
                }
                appendLine("- Sample: `${c.sampleHex}`")
            }
        }

        if (analysis.segmentDiffs.isNotEmpty()) {
            appendLine()
            appendLine("## Segment Action Diffs")
            for (diff in analysis.segmentDiffs) {
                appendLine("### `${diff.channel}` ${diff.direction} prefix `${diff.prefixHex}` (varying offsets: ${diff.variableOffsets.joinToString()})")
                appendLine("| Segment | Frame # | Time (s) | Hex |")
                appendLine("| :--- | ---: | ---: | :--- |")
                for (sample in diff.samples) {
                    appendLine("| `${sample.segmentName}` | #${sample.frameIndex} | ${"%.3f".format(sample.timestampSec)} | `${sample.hex}` |")
                }
            }
        }

        appendLine()
        appendLine("## Captured Frames")
        appendLine("| Frame # | Time (s) | Dir | Channel | Len | Hex |")
        appendLine("| ---: | ---: | :--- | :--- | ---: | :--- |")
        for (f in trace.frames) {
            appendLine("| #${f.frameIndex} | ${"%.3f".format(f.timestampSec)} | ${f.direction} | `${f.channel}` | ${f.payload.size} | `${f.payload.toHex()}` |")
        }
    }

    private fun renderJson(
        sourceFile: Path,
        trace: DecodedSnoopTrace,
        analysis: SnoopAnalysisReport,
    ): String {
        val root = JsonValue.Object(
            linkedMapOf(
                "source" to JsonValue.StringValue(sourceFile.fileName.toString()),
                "totalAppFrames" to JsonValue.NumberValue(analysis.totalAppFrames.toString()),
                "handles" to JsonValue.Object(
                    analysis.macByHandle.entries.associate { (h, mac) ->
                        "0x%04X".format(h) to JsonValue.StringValue(mac)
                    },
                ),
                "channels" to JsonValue.Array(
                    analysis.channelStats.map { s ->
                        JsonValue.Object(
                            linkedMapOf(
                                "channel" to JsonValue.StringValue(s.channel),
                                "kind" to JsonValue.StringValue(s.transportKind.name),
                                "txCount" to JsonValue.NumberValue(s.txCount.toString()),
                                "rxCount" to JsonValue.NumberValue(s.rxCount.toString()),
                                "minLength" to JsonValue.NumberValue(s.minLength.toString()),
                                "maxLength" to JsonValue.NumberValue(s.maxLength.toString()),
                                "commonLengths" to JsonValue.Array(s.commonLengths.map { JsonValue.NumberValue(it.toString()) }),
                                "attMtu" to (s.attMtu?.let { JsonValue.NumberValue(it.toString()) } ?: JsonValue.NullValue),
                            ),
                        )
                    },
                ),
                "clusters" to JsonValue.Array(
                    analysis.clusters.map { c ->
                        JsonValue.Object(
                            linkedMapOf(
                                "channel" to JsonValue.StringValue(c.channel),
                                "direction" to JsonValue.StringValue(c.direction.name),
                                "prefixHex" to JsonValue.StringValue(c.prefixHex),
                                "frameCount" to JsonValue.NumberValue(c.frameCount.toString()),
                                "byteRoles" to JsonValue.Array(c.byteRoles.map { JsonValue.StringValue(it.name.lowercase()) }),
                                "checksumCandidates" to JsonValue.Array(
                                    c.checksumCandidates.map { chk ->
                                        JsonValue.Object(
                                            linkedMapOf(
                                                "algorithm" to JsonValue.StringValue(chk.algorithm),
                                                "widthBytes" to JsonValue.NumberValue(chk.widthBytes.toString()),
                                                "endianness" to JsonValue.StringValue(chk.endianness),
                                                "sliceStart" to JsonValue.NumberValue(chk.sliceStart.toString()),
                                                "hitRate" to JsonValue.NumberValue(chk.hitRate.toString()),
                                            ),
                                        )
                                    },
                                ),
                            ),
                        )
                    },
                ),
                "segmentDiffs" to JsonValue.Array(
                    analysis.segmentDiffs.map { d ->
                        JsonValue.Object(
                            linkedMapOf(
                                "channel" to JsonValue.StringValue(d.channel),
                                "direction" to JsonValue.StringValue(d.direction.name),
                                "prefixHex" to JsonValue.StringValue(d.prefixHex),
                                "variableOffsets" to JsonValue.Array(d.variableOffsets.map { JsonValue.NumberValue(it.toString()) }),
                                "samples" to JsonValue.Array(
                                    d.samples.map { s ->
                                        JsonValue.Object(
                                            linkedMapOf(
                                                "segment" to JsonValue.StringValue(s.segmentName),
                                                "frameIndex" to JsonValue.NumberValue(s.frameIndex.toString()),
                                                "timestampSec" to JsonValue.NumberValue("%.6f".format(s.timestampSec)),
                                                "hex" to JsonValue.StringValue(s.hex),
                                            ),
                                        )
                                    },
                                ),
                            ),
                        )
                    },
                ),
                "frames" to JsonValue.Array(
                    trace.frames.map { f ->
                        JsonValue.Object(
                            linkedMapOf(
                                "frameIndex" to JsonValue.NumberValue(f.frameIndex.toString()),
                                "timestampSec" to JsonValue.NumberValue("%.6f".format(f.timestampSec)),
                                "direction" to JsonValue.StringValue(f.direction.name),
                                "channel" to JsonValue.StringValue(f.channel),
                                "hex" to JsonValue.StringValue(f.payload.toHex()),
                            ),
                        )
                    },
                ),
            ),
        )
        return JsonWriter.writePretty(root)
    }

    private fun renderFixture(trace: DecodedSnoopTrace, segments: List<TimeSegmentSpec>): String {
        val dominantTransport = when (trace.frames.firstOrNull()?.transportKind) {
            AppTransportKind.ATT -> "gatt"
            AppTransportKind.RFCOMM -> "rfcomm"
            AppTransportKind.L2CAP_COC -> "l2cap"
            null -> "gatt"
        }
        val cases = if (segments.isNotEmpty()) {
            segments.mapNotNull { seg ->
                val segFrames = trace.frames.filter { it.timestampSec in seg.startSec..seg.endSec }
                if (segFrames.isEmpty()) null else seg.name to segFrames
            }.ifEmpty { listOf("captured_flow" to trace.frames) }
        } else {
            listOf("captured_flow" to trace.frames)
        }

        return buildString {
            appendLine("// Auto-generated offline replay draft from BTSnoop inspection.")
            appendLine("// Channel names default to \"default\"; adjust if using multi-channel definitions.")
            appendLine("{")
            appendLine("  name: \"captured_snoop_fixture\",")
            appendLine("  transport: \"$dominantTransport\",")
            appendLine("  cases: [")
            for ((caseName, caseFrames) in cases) {
                appendLine("    {")
                appendLine("      name: ${JsonWriter.quote(caseName)},")
                appendLine("      steps: [")
                appendLine("        { op: \"connect\" },")
                for (frame in caseFrames) {
                    val hex = frame.payload.toHex()
                    val comment = "// frame #${frame.frameIndex} (${frame.channel}) @ ${"%.3f".format(frame.timestampSec)}s"
                    when (frame.direction) {
                        PacketDirection.TX -> appendLine("        { op: \"assertTx\", channel: \"default\", hex: ${JsonWriter.quote(hex)} }, $comment")
                        PacketDirection.RX -> appendLine("        { op: \"rx\", channel: \"default\", hex: ${JsonWriter.quote(hex)} }, $comment")
                    }
                }
                appendLine("      ],")
                appendLine("    },")
            }
            appendLine("  ],")
            appendLine("}")
        }
    }

    private fun renderDraftDsl(
        trace: DecodedSnoopTrace,
        analysis: SnoopAnalysisReport,
    ): String {
        val primary = analysis.channelStats.maxByOrNull { it.txCount + it.rxCount }
        val bestChecksum = analysis.clusters.flatMap { it.checksumCandidates }.maxByOrNull { it.hitRate }
        val hasDelimited = trace.frames.any { f ->
            f.payload.size >= 4 && (f.payload.first().toInt() and 0xFF) == 0x3E && (f.payload.last().toInt() and 0xFF) == 0x3C
        }
        val recommendedFamily = when (primary?.transportKind) {
            AppTransportKind.ATT, null -> "@std/families/gatt-tlv.base.btdsl.json5"
            AppTransportKind.RFCOMM -> if (hasDelimited) {
                "@std/families/rfcomm-delimited.base.btdsl.json5"
            } else {
                "@std/families/rfcomm-length-prefixed.base.btdsl.json5"
            }
            AppTransportKind.L2CAP_COC -> "@std/families/l2cap-framed.base.btdsl.json5"
        }

        val detectedMagic = analysis.clusters
            .firstOrNull { it.direction == PacketDirection.TX }
            ?.let { c ->
                val constPrefix = c.byteRoles.takeWhile { it == FieldRole.CONST }.size
                if (constPrefix in 1..4) {
                    c.sampleHex.split(' ').take(constPrefix).joinToString(" ")
                } else {
                    null
                }
            }

        return buildString {
            appendLine("// Draft definition skeleton generated by btxc snoop-inspect.")
            appendLine("// Observed channels: " + analysis.channelStats.joinToString { it.channel }.ifBlank { "none" })
            if (bestChecksum != null) {
                appendLine("// Detected checksum candidate: ${bestChecksum.algorithm} (${bestChecksum.endianness}, sliceStart=${bestChecksum.sliceStart}, hits=${bestChecksum.hits}/${bestChecksum.total})")
            }
            appendLine("{")
            appendLine("  \$extends: ${JsonWriter.quote(recommendedFamily)},")
            appendLine("  \$mixins: [")
            appendLine("    \"@std/mixins/battery-lrc.mixin.btdsl.json5\",")
            appendLine("  ],")
            appendLine("  \$params: {")
            appendLine("    id: \"draft.device\",")
            appendLine("    displayName: \"Draft Device\",")
            if (primary?.transportKind == AppTransportKind.ATT || primary == null) {
                appendLine("    serviceUuid: \"00000000-0000-1000-8000-00805f9b34fb\", // TODO: verify GATT service UUID")
                appendLine("    writeUuid: \"00000000-0000-1000-8000-00805f9b34fb\",   // TODO: map from ${primary?.channel ?: "att:write"}")
                appendLine("    notifyUuid: \"00000000-0000-1000-8000-00805f9b34fb\",  // TODO: map from notify handle")
            } else if (primary.transportKind == AppTransportKind.RFCOMM) {
                appendLine("    serviceUuid: \"00001101-0000-1000-8000-00805f9b34fb\", // TODO: verify RFCOMM UUID (${primary.channel})")
            } else {
                val psmHex = primary.channel.removePrefix("l2cap:")
                appendLine("    psm: $psmHex,")
            }
            if (detectedMagic != null) {
                appendLine("    magic: ${JsonWriter.quote(detectedMagic)},")
                appendLine("    magicWidth: ${detectedMagic.split(' ').size},")
            }
            appendLine("    // TODO: fill batteryRequest / batteryResponse / batteryPayload from snoop-report.md")
            appendLine("  },")
            appendLine("}")
        }
    }
}
