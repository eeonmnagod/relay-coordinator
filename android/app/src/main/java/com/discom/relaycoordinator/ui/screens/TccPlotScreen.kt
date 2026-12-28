package com.discom.relaycoordinator.ui.screens

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.discom.relaycoordinator.data.FaultType
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.domain.RelayEngine
import com.discom.relaycoordinator.domain.RelayParsers
import com.discom.relaycoordinator.ota.JsTccCurve
import com.discom.relaycoordinator.ota.OtaConfigHolder
import com.discom.relaycoordinator.ui.MainUiState
import com.discom.relaycoordinator.ui.components.DropdownField
import com.discom.relaycoordinator.ui.theme.RelayColors
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

private data class PlottedCurve(
    val relay: RelayRecord,
    val color: Color,
    val points: List<Pair<Double, Double>>,
    val maxPhysBase: Double?,
    val isDashed: Boolean = false
)

@Composable
fun TccPlotScreen(
    uiState: MainUiState,
    onEvaluateTccCurves: suspend (
        relays: List<RelayRecord>,
        baseVoltageKv: Double,
        faultType: FaultType,
        sampleCurrents: DoubleArray,
        showMpptcl: Boolean
    ) -> List<JsTccCurve>?,
    modifier: Modifier = Modifier
) {
    var baseVoltageStr by remember { mutableStateOf(RelaySchema.DEFAULT_PLOT_BASE_VOLTAGE) }
    var faultType by remember { mutableStateOf(FaultType.OC) }
    var selectedSubstation by remember { mutableStateOf("ALL") }
    var showMpptclCurve by remember { mutableStateOf(true) }
    var crosshairCurrentA by remember { mutableStateOf<Double?>(null) }
    val hiddenIds = remember { mutableStateMapOf<Long, Boolean>() }

    val substations = uiState.substations
    val activeSs = if (selectedSubstation != "ALL" && selectedSubstation !in substations) {
        "ALL"
    } else selectedSubstation

    if (uiState.relays.isEmpty()) {
        Box(modifier = modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "Add or import relays first to visualize Time-Current Characteristic (TCC) curves offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = RelayColors.OnSurfaceVariant
            )
        }
        return
    }

    val baseV = RelayParsers.parseVoltage(baseVoltageStr)
    val relaysToPlot = remember(uiState.relays, activeSs) {
        if (activeSs == "ALL") uiState.relays else uiState.relays.filter { it.substation == activeSs }
    }

    val sampleCurrents = remember {
        val n = 360
        val minLog = log10(10.0)
        val maxLog = log10(25000.0)
        DoubleArray(n) { i -> 10.0.pow(minLog + (maxLog - minLog) * i / (n - 1)) }
    }

    // Evaluate OTA JS curves asynchronously (falls back cleanly to Kotlin RelayEngine if JS isn't ready)
    var jsCurves by remember { mutableStateOf<List<JsTccCurve>?>(null) }
    LaunchedEffect(relaysToPlot, baseV, faultType, showMpptclCurve, uiState.otaStatus.bundleVersion) {
        jsCurves = onEvaluateTccCurves(relaysToPlot, baseV, faultType, sampleCurrents, showMpptclCurve)
    }

    val fallbackCurves = remember(relaysToPlot, baseV, faultType, showMpptclCurve, uiState.otaStatus.bundleVersion) {
        val cfg = OtaConfigHolder.current
        val list = mutableListOf<PlottedCurve>()
        if (showMpptclCurve && (faultType == FaultType.OC || baseV >= 30.0)) {
            val m = cfg.mpptclDefaultRelay
            val mV = RelayParsers.parseVoltage(m.voltage)
            val mPu = if (faultType == FaultType.OC) m.ocPickupA else m.efPickupA
            val mTms = if (faultType == FaultType.OC) m.ocTms else m.efTms
            val (mK, mAlpha) = RelayEngine.curveParamsFor(m.curve)
            val pts = mutableListOf<Pair<Double, Double>>()
            if (mPu != null && mTms != null) {
                for (fcBase in sampleCurrents) {
                    val t = RelayEngine.calcTime(fcBase * (baseV / mV), mPu, mTms, mK, mAlpha)
                    if (!t.isNaN()) pts.add(fcBase to t)
                }
            }
            list.add(
                PlottedCurve(
                    relay = m,
                    color = RelayColors.SourceText,
                    points = pts,
                    maxPhysBase = null,
                    isDashed = true
                )
            )
        }

        relaysToPlot.forEachIndexed { idx, row ->
            val rowV = RelayParsers.parseVoltage(row.voltage)
            if (faultType == FaultType.EF && (rowV != baseV || RelayEngine.is33kvPtrRelay(row))) {
                return@forEachIndexed
            }

            val (cConst, cAlpha) = RelayEngine.curveParamsFor(row.curve)
            val pu = if (faultType == FaultType.OC) row.ocPickupA else row.efPickupA
            val tms = if (faultType == FaultType.OC) row.ocTms else row.efTms
            val inst = if (faultType == FaultType.OC) row.ocInstA else row.efInstA
            if (pu == null || tms == null || pu <= 0.0 || tms <= 0.0) return@forEachIndexed

            val maxPhysBase = if (faultType == FaultType.OC) {
                val stats = RelayEngine.calculatePtrNgrAndSc(
                    rowV, row.ptrMva, row.ptrZPct, row.ptrNgrOhms, row.ctA
                )
                stats.max3phScA?.times(rowV / baseV)
            } else {
                null
            }
            val instBase = if (inst != null && inst > 0.0) inst * (rowV / baseV) else null

            val pts = mutableListOf<Pair<Double, Double>>()
            for (fcBase in sampleCurrents) {
                if (maxPhysBase != null && fcBase > maxPhysBase) continue
                if (instBase != null && fcBase > instBase) continue
                val tIdmt = RelayEngine.calcTime(fcBase * (baseV / rowV), pu, tms, cConst, cAlpha)
                if (!tIdmt.isNaN()) pts.add(fcBase to tIdmt)
            }

            val upperBound = maxPhysBase ?: 25000.0
            if (instBase != null && instBase <= upperBound) {
                val tAtInst = RelayEngine.calcTime(instBase * (baseV / rowV), pu, tms, cConst, cAlpha)
                if (!tAtInst.isNaN()) {
                    pts.add(instBase to tAtInst)
                    pts.add(instBase to cfg.instDropTimeSec)
                    pts.add(upperBound to cfg.instDropTimeSec)
                }
            }

            list.add(
                PlottedCurve(
                    relay = row,
                    color = RelayColors.CurvePalette[idx % RelayColors.CurvePalette.size],
                    points = pts,
                    maxPhysBase = maxPhysBase
                )
            )
        }
        list
    }

    val allCurves = remember(jsCurves, fallbackCurves, relaysToPlot) {
        val activeJs = jsCurves
        if (activeJs == null) {
            fallbackCurves
        } else {
            val byId = relaysToPlot.withIndex().associate { (idx, r) -> r.id to (idx to r) }
            activeJs.mapNotNull { jc ->
                if (jc.isDashed) {
                    PlottedCurve(
                        relay = RelaySchema.MPPTCL_DEFAULT_RELAY,
                        color = RelayColors.SourceText,
                        points = jc.points,
                        maxPhysBase = jc.maxPhysBase,
                        isDashed = true
                    )
                } else {
                    val pair = byId[jc.id] ?: return@mapNotNull null
                    PlottedCurve(
                        relay = pair.second,
                        color = RelayColors.CurvePalette[pair.first % RelayColors.CurvePalette.size],
                        points = jc.points,
                        maxPhysBase = jc.maxPhysBase,
                        isDashed = false
                    )
                }
            }
        }
    }

    val relayCurves = remember(allCurves) { allCurves.filterNot { it.isDashed } }

    val recLimitBase: Double? = uiState.marginOverlay?.let { overlay ->
        val rawLim = if (faultType == FaultType.OC) overlay.ocLimitA else overlay.efLimitA
        rawLim?.let { it * (overlay.downstreamVoltageKv / baseV) }
    }

    val mpptcl = RelaySchema.MPPTCL_DEFAULT_RELAY
    val mpptclPuLabel = if (faultType == FaultType.OC) {
        "${mpptcl.ocPickupA?.toInt() ?: 300}A"
    } else {
        "${mpptcl.efPickupA?.toInt() ?: 80}A"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DropdownField(
                        label = "Base Voltage",
                        options = RelaySchema.PLOT_BASE_VOLTAGES,
                        selected = baseVoltageStr,
                        onSelected = { baseVoltageStr = it },
                        modifier = Modifier.weight(0.45f)
                    )
                    DropdownField(
                        label = "Substation Filter",
                        options = listOf("ALL") + substations,
                        selected = activeSs,
                        onSelected = { selectedSubstation = it },
                        modifier = Modifier.weight(0.55f)
                    )
                }

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    FaultType.entries.forEachIndexed { i, ft ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(i, FaultType.entries.size),
                            selected = faultType == ft,
                            onClick = { faultType = ft },
                            label = {
                                Text(
                                    if (ft == FaultType.OC) "Phase OC" else "Earth Fault (EF)",
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showMpptclCurve = !showMpptclCurve },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = showMpptclCurve,
                        onCheckedChange = { showMpptclCurve = it }
                    )
                    Text(
                        "Overlay MPPTCL Source Curve (${mpptcl.voltage} | $mpptclPuLabel, TMS ${mpptcl.ocTms})",
                        style = MaterialTheme.typography.bodySmall,
                        color = RelayColors.SourceText,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "TCC Plot · ${faultType.key} (Base: $baseVoltageStr)",
                        style = MaterialTheme.typography.titleSmall,
                        color = RelayColors.OnSurface
                    )
                    if (crosshairCurrentA != null) {
                        Text(
                            "Clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.Primary,
                            modifier = Modifier.clickable { crosshairCurrentA = null }
                        )
                    } else {
                        Text(
                            "Tap / drag to inspect",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.OnSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                TccLogLogCanvas(
                    curves = allCurves.filter { it.isDashed || hiddenIds[it.relay.id] != true },
                    faultType = faultType,
                    recLimitBase = recLimitBase,
                    crosshairCurrentA = crosshairCurrentA,
                    onCrosshairChange = { crosshairCurrentA = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                )

                Spacer(Modifier.height(4.dp))
                Text(
                    "X: Fault Current (A) referred to $baseVoltageStr  |  Y: Operating Time (s) [Log-Log]",
                    style = MaterialTheme.typography.labelSmall,
                    color = RelayColors.OnSurfaceVariant
                )

                if (showMpptclCurve) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Blue dashed line: MPPTCL Default Source (${mpptcl.ctA?.toInt() ?: 400}/1A, ${faultType.key} $mpptclPuLabel, TMS ${mpptcl.ocTms})",
                        style = MaterialTheme.typography.labelSmall,
                        color = RelayColors.SourceText,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (recLimitBase != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        String.format(
                            Locale.US,
                            "Red dashed line: Rec. %s High-Set Limit = %.0f A (at %s base)",
                            faultType.key,
                            recLimitBase,
                            baseVoltageStr
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = RelayColors.FailText,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        crosshairCurrentA?.let { iCross ->
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        String.format(
                            Locale.US,
                            "Inspecting Fault Current: %.0f A (at %s base)",
                            iCross,
                            baseVoltageStr
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = RelayColors.Primary
                    )
                    allCurves.filter { it.isDashed || hiddenIds[it.relay.id] != true }.forEach { curve ->
                        val r = curve.relay
                        val rowV = RelayParsers.parseVoltage(r.voltage)
                        val (cConst, cAlpha) = RelayEngine.curveParamsFor(r.curve)
                        val pu = if (faultType == FaultType.OC) r.ocPickupA else r.efPickupA
                        val tms = if (faultType == FaultType.OC) r.ocTms else r.efTms
                        val inst = if (faultType == FaultType.OC) r.ocInstA else r.efInstA
                        val instBase = inst?.takeIf { it > 0 }?.times(rowV / baseV)
                        val fcRelay = iCross * (baseV / rowV)

                        val timeStr = when {
                            curve.maxPhysBase != null && iCross > curve.maxPhysBase ->
                                "> max limit (${curve.maxPhysBase.toInt()} A)"
                            instBase != null && iCross >= instBase ->
                                String.format(Locale.US, "%.3f s (Inst)", OtaConfigHolder.current.instDropTimeSec)
                            else -> {
                                val t = RelayEngine.calcTime(fcRelay, pu, tms, cConst, cAlpha)
                                if (t.isNaN()) "No trip" else String.format(Locale.US, "%.3f s", t)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(curve.color)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (curve.isDashed) "MPPTCL Default Source (${r.voltage})"
                                    else "${r.substation} · ${r.feeder} (${r.voltage})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (curve.isDashed) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                timeStr,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = RelayColors.OnSurface
                            )
                        }
                    }
                }
            }
        }

        Text(
            "Visible Relays (tap to toggle)",
            style = MaterialTheme.typography.labelMedium,
            color = RelayColors.OnSurfaceVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            relayCurves.forEach { curve ->
                val isVisible = hiddenIds[curve.relay.id] != true
                FilterChip(
                    selected = isVisible,
                    onClick = { hiddenIds[curve.relay.id] = isVisible },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (isVisible) curve.color else Color.LightGray)
                        )
                    },
                    label = {
                        Text(
                            "${curve.relay.feeder} (${curve.relay.voltage})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
        Spacer(Modifier.height(72.dp))
    }
}

@Composable
private fun TccLogLogCanvas(
    curves: List<PlottedCurve>,
    faultType: FaultType,
    recLimitBase: Double?,
    crosshairCurrentA: Double?,
    onCrosshairChange: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val xMinLog = remember { log10(10.0) }
    val xMaxLog = remember { log10(25000.0) }
    val yMinLog = remember { log10(0.01) }
    val yMaxLog = remember { log10(100.0) }

    val padLeft = 46.dp
    val padRight = 12.dp
    val padTop = 14.dp
    val padBottom = 26.dp

    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#4B5B6E")
            textSize = 27f
        }
    }
    val ngrLabelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#7C3AED")
            textSize = 24f
            isFakeBoldText = true
        }
    }
    val limitLabelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.parseColor("#B71C1C")
            textSize = 24f
            isFakeBoldText = true
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFFAFCFF))
            .border(1.dp, RelayColors.Outline.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(xMinLog, xMaxLog) {
                    detectTapGestures { offset ->
                        val leftPx = padLeft.toPx()
                        val rightPx = size.width - padRight.toPx()
                        val chartW = (rightPx - leftPx).coerceAtLeast(1f)
                        val frac = ((offset.x - leftPx) / chartW).coerceIn(0f, 1f)
                        onCrosshairChange(10.0.pow(xMinLog + frac * (xMaxLog - xMinLog)))
                    }
                }
                .pointerInput(xMinLog, xMaxLog) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val leftPx = padLeft.toPx()
                        val rightPx = size.width - padRight.toPx()
                        val chartW = (rightPx - leftPx).coerceAtLeast(1f)
                        val frac = ((change.position.x - leftPx) / chartW).coerceIn(0f, 1f)
                        onCrosshairChange(10.0.pow(xMinLog + frac * (xMaxLog - xMinLog)))
                    }
                }
        ) {
            val left = padLeft.toPx()
            val right = size.width - padRight.toPx()
            val top = padTop.toPx()
            val bottom = size.height - padBottom.toPx()
            val chartW = (right - left).coerceAtLeast(1f)
            val chartH = (bottom - top).coerceAtLeast(1f)

            fun xOf(currentA: Double): Float {
                val frac = ((log10(currentA) - xMinLog) / (xMaxLog - xMinLog)).toFloat()
                return left + frac * chartW
            }

            fun yOf(timeSec: Double): Float {
                val frac = ((log10(timeSec) - yMinLog) / (yMaxLog - yMinLog)).toFloat()
                return bottom - frac * chartH
            }

            val minorMults = listOf(2, 3, 4, 5, 6, 7, 8, 9)
            for (dec in listOf(10.0, 100.0, 1000.0, 10000.0)) {
                for (m in minorMults) {
                    val v = dec * m
                    if (v > 25000.0) continue
                    val x = xOf(v)
                    drawLine(Color(0xFFE5ECF4), Offset(x, top), Offset(x, bottom), 1f)
                }
            }
            for (dec in listOf(0.01, 0.1, 1.0, 10.0)) {
                for (m in minorMults) {
                    val v = dec * m
                    if (v > 100.0) continue
                    val y = yOf(v)
                    drawLine(Color(0xFFE5ECF4), Offset(left, y), Offset(right, y), 1f)
                }
            }

            val xMajors = listOf(10.0 to "10", 100.0 to "100", 1000.0 to "1k", 10000.0 to "10k")
            labelPaint.textAlign = Paint.Align.CENTER
            for ((v, lbl) in xMajors) {
                val x = xOf(v)
                drawLine(Color(0xFFCBD5E1), Offset(x, top), Offset(x, bottom), 1.6f)
                drawContext.canvas.nativeCanvas.drawText(lbl, x, bottom + 34f, labelPaint)
            }

            val yMajors = listOf(0.01 to "0.01", 0.1 to "0.1", 1.0 to "1", 10.0 to "10", 100.0 to "100")
            labelPaint.textAlign = Paint.Align.RIGHT
            for ((v, lbl) in yMajors) {
                val y = yOf(v)
                drawLine(Color(0xFFCBD5E1), Offset(left, y), Offset(right, y), 1.6f)
                drawContext.canvas.nativeCanvas.drawText(lbl, left - 10f, y + 9f, labelPaint)
            }

            drawLine(Color(0xFF64748B), Offset(left, top), Offset(left, bottom), 2f)
            drawLine(Color(0xFF64748B), Offset(left, bottom), Offset(right, bottom), 2f)

            clipRect(left = left, top = top, right = right, bottom = bottom) {
                if (faultType == FaultType.EF) {
                    val dotEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    curves.forEach { c ->
                        val maxPhys = c.maxPhysBase ?: return@forEach
                        if (maxPhys in 10.0..25000.0) {
                            val x = xOf(maxPhys)
                            drawLine(
                                color = RelayColors.NgrPurple,
                                start = Offset(x, top),
                                end = Offset(x, bottom),
                                strokeWidth = 2.4f,
                                pathEffect = dotEffect
                            )
                            drawContext.canvas.nativeCanvas.drawText(
                                "NGR ${maxPhys.toInt()}A",
                                (x + 6f).coerceAtMost(right - 110f),
                                bottom - 12f,
                                ngrLabelPaint
                            )
                        }
                    }
                }

                val dashedCurveEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                curves.forEach { curve ->
                    if (curve.points.size < 2) return@forEach
                    val path = Path()
                    var started = false
                    for ((iA, tS) in curve.points) {
                        if (iA < 10.0 || iA > 25000.0 || tS <= 0.0) continue
                        val px = xOf(iA)
                        val py = yOf(tS.coerceIn(0.01, 100.0))
                        if (!started) {
                            path.moveTo(px, py)
                            started = true
                        } else {
                            path.lineTo(px, py)
                        }
                    }
                    if (started) {
                        drawPath(
                            path = path,
                            color = curve.color,
                            style = Stroke(
                                width = if (curve.isDashed) 6f else 5f,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                                pathEffect = if (curve.isDashed) dashedCurveEffect else null
                            )
                        )
                    }
                }

                if (recLimitBase != null && recLimitBase in 10.0..25000.0) {
                    val x = xOf(recLimitBase)
                    drawLine(
                        color = RelayColors.FailAccent,
                        start = Offset(x, top),
                        end = Offset(x, bottom),
                        strokeWidth = 3f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        "Rec HS ${recLimitBase.toInt()}A",
                        (x + 6f).coerceAtMost(right - 130f),
                        top + 28f,
                        limitLabelPaint
                    )
                }

                if (crosshairCurrentA != null && crosshairCurrentA in 10.0..25000.0) {
                    val cx = xOf(crosshairCurrentA)
                    drawLine(
                        color = Color(0xFF0F172A).copy(alpha = 0.65f),
                        start = Offset(cx, top),
                        end = Offset(cx, bottom),
                        strokeWidth = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )
                }
            }
        }
    }
}
