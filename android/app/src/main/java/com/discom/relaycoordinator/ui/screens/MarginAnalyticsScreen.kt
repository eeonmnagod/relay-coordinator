package com.discom.relaycoordinator.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.discom.relaycoordinator.data.HighSetResult
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.ui.MainUiState
import com.discom.relaycoordinator.ui.components.DropdownField
import com.discom.relaycoordinator.ui.components.SectionHeader
import com.discom.relaycoordinator.ui.components.fmtNum
import com.discom.relaycoordinator.ui.theme.RelayColors
import java.util.Locale

@Composable
fun MarginAnalyticsScreen(
    uiState: MainUiState,
    onCalculate: (RelayRecord, RelayRecord, Int) -> Unit,
    onMarginChanged: (Int) -> Unit,
    onJumpToPlot: () -> Unit,
    onShareAnalytics: () -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (uiState.relays.isEmpty()) {
        Column(
            modifier = modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "Need at least 1 Relay",
                style = MaterialTheme.typography.titleLarge,
                color = RelayColors.OnSurface
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Load or save at least one relay to compare against MPPTCL Default Source (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000).",
                style = MaterialTheme.typography.bodyMedium,
                color = RelayColors.OnSurfaceVariant
            )
        }
        return
    }

    val relayLabels = remember(uiState.relays) {
        uiState.relays.mapIndexed { idx, r -> "${idx + 1}. ${r.displayLabel}" }
    }
    val upstreamOptions = remember(relayLabels) {
        listOf(RelaySchema.MPPTCL_DEFAULT_LABEL) + relayLabels
    }

    var upIndex by remember(upstreamOptions) { mutableIntStateOf(0) } // Defaults to MPPTCL Default
    var downIndex by remember(relayLabels) { mutableIntStateOf(0) }
    var sliderMarginMs by remember(uiState.marginMs) { mutableStateOf(uiState.marginMs.toFloat()) }

    val safeUpIdx = upIndex.coerceIn(0, upstreamOptions.lastIndex)
    val safeDownIdx = downIndex.coerceIn(0, relayLabels.lastIndex)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SectionHeader("Upstream → Downstream Pair")
                Text(
                    "Check exact High-Set Hard Ceiling limits for any relay pair, including MPPTCL 132/33 kV Default Source (offline).",
                    style = MaterialTheme.typography.bodySmall,
                    color = RelayColors.OnSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DropdownField(
                            label = "Upstream Relay",
                            options = upstreamOptions,
                            selected = upstreamOptions[safeUpIdx],
                            onSelected = { chosen ->
                                val idx = upstreamOptions.indexOf(chosen)
                                if (idx >= 0) upIndex = idx
                            }
                        )
                        DropdownField(
                            label = "Downstream Relay",
                            options = relayLabels,
                            selected = relayLabels[safeDownIdx],
                            onSelected = { chosen ->
                                val idx = relayLabels.indexOf(chosen)
                                if (idx >= 0) downIndex = idx
                            }
                        )
                    }
                    IconButton(
                        enabled = safeUpIdx > 0, // Can't swap MPPTCL virtual source into downstream
                        onClick = {
                            if (safeUpIdx > 0) {
                                val oldUpAsRelayIdx = safeUpIdx - 1
                                val oldDownAsUpIdx = safeDownIdx + 1
                                upIndex = oldDownAsUpIdx
                                downIndex = oldUpAsRelayIdx
                            }
                        }
                    ) {
                        Icon(
                            Icons.Filled.SwapVert,
                            contentDescription = "Swap relays",
                            tint = if (safeUpIdx > 0) RelayColors.Primary else RelayColors.Outline
                        )
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Coordination Margin",
                            style = MaterialTheme.typography.labelMedium,
                            color = RelayColors.OnSurface
                        )
                        Text(
                            "${sliderMarginMs.toInt()} ms",
                            style = MaterialTheme.typography.labelMedium,
                            color = RelayColors.Primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = sliderMarginMs,
                        onValueChange = { sliderMarginMs = it },
                        valueRange = 50f..400f,
                        steps = 6,
                        onValueChangeFinished = { onMarginChanged(sliderMarginMs.toInt()) }
                    )
                }

                Button(
                    onClick = {
                        val upRelay = if (safeUpIdx == 0) {
                            RelaySchema.MPPTCL_DEFAULT_RELAY
                        } else {
                            uiState.relays[safeUpIdx - 1]
                        }
                        onCalculate(
                            upRelay,
                            uiState.relays[safeDownIdx],
                            sliderMarginMs.toInt()
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Calculate, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Calculate High-Set Limits")
                }
            }
        }

        uiState.lastMargin?.let { res ->
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SectionHeader("Coordination Limit Result (${res.marginMs} ms)")

                    val reflectionMsg = if (res.sameVoltage) {
                        "Same Voltage Bus: No transformer reflection applied."
                    } else {
                        String.format(
                            Locale.US,
                            "Transformer Reflection (OC only): Downstream faults multiplied by %.3f",
                            res.transRatio
                        )
                    }
                    Text(
                        text = reflectionMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = RelayColors.Primary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFEFF6FF), RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )

                    LimitBreakdownBlock(
                        title = "Phase Overcurrent (OC)",
                        result = res.ocResult,
                        physicalLabel = "PTR %Z 3Ph Fault Ceiling",
                        effectiveLimitA = res.ocResult.finalLimitA,
                        overrideCaption = null
                    )

                    HorizontalDivider(color = RelayColors.SurfaceVariant)

                    if (res.efResult.message.startsWith("Ignored", ignoreCase = true) ||
                        res.efResult.message.startsWith("Not Required", ignoreCase = true)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Earth Fault (EF)", style = MaterialTheme.typography.titleSmall, color = RelayColors.OnSurface)
                            Text(
                                text = res.efResult.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = RelayColors.SourceText,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(RelayColors.SourceBg, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            )
                        }
                    } else {
                        LimitBreakdownBlock(
                            title = "Earth Fault (EF)",
                            result = res.efResult,
                            physicalLabel = "EF Physical Ceiling",
                            effectiveLimitA = res.practicalEfLimitA,
                            overrideCaption = if (res.efConstrainedByOc) {
                                "Constrained further by practical OC High-Set limit."
                            } else null
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = onJumpToPlot, modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("View on TCC")
                        }
                        OutlinedButton(onClick = onShareAnalytics, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Share, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Share CSV")
                        }
                    }
                }
            }
        }

        if (uiState.analyticsHistory.isNotEmpty()) {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionHeader(
                            "Saved Offline History (${uiState.analyticsHistory.size})",
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onClearHistory) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Clear")
                        }
                    }

                    uiState.analyticsHistory.take(8).forEach { h ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(RelayColors.Background, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                "${h.timestamp} · ${h.marginMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.OnSurfaceVariant
                            )
                            Text(
                                "Up: ${h.upstreamRelay}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Down: ${h.downstreamRelay}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "OC <= ${fmtNum(h.ocRecommendedLimitA, 0, "A")}  |  EF <= ${fmtNum(h.efRecommendedLimitA, 0, "A")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.Primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LimitBreakdownBlock(
    title: String,
    result: HighSetResult,
    physicalLabel: String,
    effectiveLimitA: Double?,
    overrideCaption: String?
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = RelayColors.OnSurface)
        result.mathLimitA?.let {
            Text("• Math Limit: ${fmtNum(it, 0, "A")}", style = MaterialTheme.typography.bodySmall)
        }
        result.ceilingLimitA?.let {
            Text("• Upstream Ceiling: ${fmtNum(it, 0, "A")}", style = MaterialTheme.typography.bodySmall)
        }
        result.physicalCeilingA?.let {
            Text("• $physicalLabel: ${fmtNum(it, 0, "A")}", style = MaterialTheme.typography.bodySmall)
        }

        if (effectiveLimitA != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RelayColors.FailBg, RoundedCornerShape(8.dp))
                    .padding(10.dp)
            ) {
                Text(
                    "Required Setting: Set ${if (title.contains("OC")) "OC" else "EF"} High-Set <= ${fmtNum(effectiveLimitA, 0, "A")}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = RelayColors.FailText
                )
                Text(
                    overrideCaption ?: result.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = RelayColors.FailText.copy(alpha = 0.85f)
                )
            }
        } else {
            Text(
                result.message,
                style = MaterialTheme.typography.bodySmall,
                color = RelayColors.WarnText,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RelayColors.WarnBg, RoundedCornerShape(8.dp))
                    .padding(10.dp)
            )
        }
    }
}
