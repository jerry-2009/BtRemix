package com.Fusion.Btremix.ui.renderer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateValue
import io.github.suqi8.coui.kmp.basic.VerticalSlider
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.round

internal fun snapGain(value: Float, range: ClosedFloatingPointRange<Float>, step: Float): Float {
    val snapped = if (step > 0) range.start + round((value - range.start) / step) * step else value
    return snapped.coerceIn(range)
}

@Composable
internal fun GraphicEq(
    node: UiNode.Equalizer,
    definition: LoadedDeviceDefinition,
    values: Map<String, StateValue>,
    enabled: Boolean,
    coui: Boolean,
    dispatch: (DeviceAction) -> Unit,
) {
    val bands = node.bands
    if (bands.isEmpty()) return
    val models = bands.map { definition.states.getValue(it.state) }
    val ranges = models.map { requireNotNull(it.min).toFloat()..requireNotNull(it.max).toFloat() }
    val low = ranges.minOf { it.start }
    val high = ranges.maxOf { it.endInclusive }
    val preview = remember(node, definition, enabled) { mutableStateMapOf<Int, Float>() }
    val gains = bands.mapIndexed { i, band ->
        preview[i] ?: numericValue(values[band.state]).toFloat().coerceIn(ranges[i])
    }
    fun send(i: Int, value: Float) {
        val id = bands[i].action
        val arg = numericArgument(models[i].type, value.toDouble())
        dispatch(DeviceAction(id, mapOf(actionParameter(definition, id) to arg)))
    }
    val accent = if (coui) COUITheme.colorScheme.primary else MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("均衡器", modifier = Modifier.weight(1f), color = accent)
            Text("%.1f ~ %+.1f dB".format(low, high), fontSize = 12.sp, color = accent)
            TextButton(enabled = enabled, onClick = {
                preview.clear()
                node.resetAction?.let { dispatch(DeviceAction(it)) }
                    ?: bands.indices.forEach { send(it, 0f.coerceIn(ranges[it])) }
            }) { Text("重置", color = accent) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(maxWidth / bands.size, if (bands.size <= 6) 44.dp else 62.dp)
            Column(Modifier.horizontalScroll(rememberScrollState()).width(width * bands.size)) {
                if (node.showCurve) Canvas(Modifier.fillMaxWidth().height(82.dp).padding(vertical = 6.dp)) {
                    fun y(value: Float) = size.height * (high - value) / (high - low)
                    val dx = size.width / gains.size
                    drawLine(accent.copy(alpha = 0.35f), Offset(0f, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx())
                    val curve = Path()
                    gains.forEachIndexed { i, gain ->
                        val x = dx * (i + 0.5f)
                        if (i == 0) curve.moveTo(x, y(gain))
                        else curve.cubicTo(x - dx / 2, y(gains[i - 1]), x - dx / 2, y(gain), x, y(gain))
                        drawCircle(accent, 3.dp.toPx(), Offset(x, y(gain)))
                    }
                    drawPath(curve, accent, style = Stroke(2.dp.toPx()))
                }
                Row {
                    bands.forEachIndexed { i, band ->
                        Column(Modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally) {
                            val model = models[i]
                            val range = ranges[i]
                            val step = model.step?.toFloat() ?: if (model.type == com.Fusion.Btremix.definition.api.StateDefinitionType.INTEGER) 1f else 0f
                            val change: (Float) -> Unit = { preview[i] = snapGain(it, range, step) }
                            val finish: () -> Unit = { preview.remove(i)?.let { send(i, it) } }
                            val count = steps(step.toDouble(), range).coerceAtMost(1000)
                            Text("%+.1f dB".format(gains[i]), fontSize = 12.sp, color = accent)
                            val track = Modifier.size(40.dp, 154.dp)
                            if (coui) {
                                VerticalSlider(value = gains[i], onValueChange = change, modifier = track,
                                    enabled = enabled, valueRange = range, steps = count, onValueChangeFinished = finish)
                            } else {
                                Slider(value = gains[i], onValueChange = change, enabled = enabled, steps = count,
                                    valueRange = range, onValueChangeFinished = finish,
                                    modifier = track.layout { measurable, constraints ->
                                        val child = measurable.measure(Constraints.fixed(constraints.maxHeight, constraints.maxWidth))
                                        layout(child.height, child.width) {
                                            child.place((child.height - child.width) / 2, (child.width - child.height) / 2)
                                        }
                                    }.rotate(-90f))
                            }
                            Text(band.label ?: model.displayName ?: band.state, fontSize = 11.sp, color = accent)
                        }
                    }
                }
            }
        }
    }
}
