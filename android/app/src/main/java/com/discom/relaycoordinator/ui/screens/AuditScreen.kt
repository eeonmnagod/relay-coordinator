package com.discom.relaycoordinator.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.ui.MainUiState
import com.discom.relaycoordinator.ui.components.DropdownField
import com.discom.relaycoordinator.ui.components.KpiCard
import com.discom.relaycoordinator.ui.components.MetricCell
import com.discom.relaycoordinator.ui.components.StatusPill
import com.discom.relaycoordinator.ui.components.fmtNum
import com.discom.relaycoordinator.ui.theme.RelayColors

@Composable
fun AuditScreen(
    uiState: MainUiState,
    onAddRelay: () -> Unit,
    onEditRelay: (RelayRecord) -> Unit,
    onDeleteRelay: (RelayRecord) -> Unit,
    onUpdateSubstationUpstream: (String, String) -> Unit,
    onLoadSample: () -> Unit,
    onGoToImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedSubstation by remember { mutableStateOf("ALL") }
    var failOnly by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<RelayRecord?>(null) }
    var showUpstreamLinker by remember { mutableStateOf(false) }

    val availableSubstations = uiState.substations
    val activeSubstation = if (selectedSubstation != "ALL" && selectedSubstation !in availableSubstations) {
        "ALL"
    } else selectedSubstation

    val filtered = remember(uiState.relays, activeSubstation, failOnly, searchQuery) {
        val q = searchQuery.trim().lowercase()
        uiState.relays.filter { r ->
            val ssOk = activeSubstation == "ALL" || r.substation == activeSubstation
            val failOk = !failOnly || r.isFailed
            val qOk = q.isEmpty() ||
                r.feeder.lowercase().contains(q) ||
                r.substation.lowercase().contains(q) ||
                r.division.lowercase().contains(q) ||
                r.hierarchy.lowercase().contains(q) ||
                r.parentRelay.lowercase().contains(q)
            ssOk && failOk && qOk
        }
    }

    val grouped = remember(filtered) { filtered.groupBy { it.substation } }

    if (uiState.relays.isEmpty()) {
        EmptyAuditState(
            onLoadSample = onLoadSample,
            onGoToImport = onGoToImport,
            onAddRelay = onAddRelay,
            modifier = modifier
        )
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 5 KPI Cards (OC + EF) in 2 clean mobile rows
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KpiCard(
                        title = "Total Audited",
                        value = "${uiState.totalCount}",
                        subtitle = "${availableSubstations.size} S/S · ${uiState.marginMs}ms",
                        accentColor = RelayColors.Primary,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = "OC HS FAIL",
                        value = "${uiState.ocHsFailCount}",
                        subtitle = if (uiState.ocHsFailCount > 0) "Reduce OC HS" else "OC HS OK",
                        accentColor = if (uiState.ocHsFailCount > 0) RelayColors.FailText else RelayColors.PassText,
                        containerColor = if (uiState.ocHsFailCount > 0) RelayColors.FailBg else RelayColors.PassBg,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = "OC TMS FAIL",
                        value = "${uiState.ocTmsFailCount}",
                        subtitle = if (uiState.ocTmsFailCount > 0) "Check OC TMS" else "OC TMS OK",
                        accentColor = if (uiState.ocTmsFailCount > 0) RelayColors.FailText else RelayColors.PassText,
                        containerColor = if (uiState.ocTmsFailCount > 0) RelayColors.FailBg else RelayColors.PassBg,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KpiCard(
                        title = "100ms EF HS FAIL",
                        value = "${uiState.efHsFailCount}",
                        subtitle = if (uiState.efHsFailCount > 0) "Reduce EF HS" else "EF HS OK",
                        accentColor = if (uiState.efHsFailCount > 0) RelayColors.FailText else RelayColors.PassText,
                        containerColor = if (uiState.efHsFailCount > 0) RelayColors.FailBg else RelayColors.PassBg,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = "EF TMS FAIL",
                        value = "${uiState.efTmsFailCount}",
                        subtitle = if (uiState.efTmsFailCount > 0) "Check EF TMS" else "EF TMS OK",
                        accentColor = if (uiState.efTmsFailCount > 0) RelayColors.FailText else RelayColors.PassText,
                        containerColor = if (uiState.efTmsFailCount > 0) RelayColors.FailBg else RelayColors.PassBg,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Collapsible Per-Substation Upstream 33kV Source Linker (MPPTCL Default or Parent S/S)
        item {
            val linkableSubstations = availableSubstations.filter { it != RelaySchema.MPPTCL_SUBSTATION }
            if (linkableSubstations.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showUpstreamLinker = !showUpstreamLinker }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Filled.Link,
                                    contentDescription = null,
                                    tint = RelayColors.Primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(
                                        "Link Upstream 33kV Sources (MPPTCL / Parent S/S)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = RelayColors.Primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "Default: MPPTCL 400/1A · OC 300A, EF 80A, 1.3s, TMS 0.1000",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = RelayColors.OnSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                if (showUpstreamLinker) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = "Toggle upstream linker",
                                tint = RelayColors.OnSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = showUpstreamLinker) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HorizontalDivider(color = RelayColors.SurfaceVariant)
                                val allCandidates = uiState.candidateUpstream33kv
                                linkableSubstations.forEach { ssName ->
                                    val options = listOf(RelaySchema.MPPTCL_DEFAULT_LABEL) +
                                        allCandidates.filterNot { it.startsWith("$ssName | ") }
                                    val current = uiState.ssUpstreamMap[ssName]
                                        ?.takeIf { it in options }
                                        ?: RelaySchema.MPPTCL_DEFAULT_LABEL
                                    DropdownField(
                                        label = "Upstream Source for $ssName",
                                        options = options,
                                        selected = current,
                                        onSelected = { chosen ->
                                            onUpdateSubstationUpstream(ssName, chosen)
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Search box
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search feeder, substation, parent, or tier…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = RelayColors.Surface,
                    unfocusedContainerColor = RelayColors.Surface
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Filter Chips
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = failOnly,
                    onClick = { failOnly = !failOnly },
                    label = { Text("FAIL Only (${uiState.relays.count { it.isFailed }})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RelayColors.FailBg,
                        selectedLabelColor = RelayColors.FailText
                    )
                )
                FilterChip(
                    selected = activeSubstation == "ALL",
                    onClick = { selectedSubstation = "ALL" },
                    label = { Text("All S/S") }
                )
                availableSubstations.forEach { ss ->
                    FilterChip(
                        selected = activeSubstation == ss,
                        onClick = { selectedSubstation = ss },
                        label = { Text(ss) }
                    )
                }
            }
        }

        if (grouped.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "No relays match your current filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = RelayColors.OnSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        }

        grouped.forEach { (ssName, relaysInSs) ->
            val ssFailCount = relaysInSs.count { it.isFailed }
            val extSource = uiState.ssUpstreamMap[ssName]
                ?.takeIf { it.isNotBlank() && it != RelaySchema.MPPTCL_DEFAULT_LABEL }
                ?.substringBeforeLast(" (")
                ?: "MPPTCL 33kV Source"
            item(key = "hdr_$ssName") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ssName,
                            style = MaterialTheme.typography.titleMedium,
                            color = RelayColors.OnSurface,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Div: ${relaysInSs.firstOrNull()?.division ?: "General"} · ${relaysInSs.size} bay(s) · Source: $extSource",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusPill(
                        text = if (ssFailCount > 0) "$ssFailCount FAIL" else "Coordinated",
                        isPass = ssFailCount == 0
                    )
                }
            }

            items(items = relaysInSs, key = { it.id }) { relay ->
                RelayAuditCard(
                    relay = relay,
                    onClick = { onEditRelay(relay) },
                    onDelete = { pendingDelete = relay }
                )
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete Relay Bay?") },
            text = { Text("Remove '${target.feeder}' from ${target.substation} and re-run coordination audit?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteRelay(target)
                        pendingDelete = null
                    }
                ) {
                    Text("Delete", color = RelayColors.FailText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RelayAuditCard(
    relay: RelayRecord,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val stripeColor = when {
        relay.isFailed -> RelayColors.FailAccent
        relay.isSource -> RelayColors.SourceAccent
        relay.isFullPass -> RelayColors.PassAccent
        else -> RelayColors.Primary
    }
    val cardBg = when {
        relay.isFailed -> Color(0xFFFFF8F8)
        relay.isSource -> RelayColors.SourceBg.copy(alpha = 0.5f)
        else -> RelayColors.Surface
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(stripeColor)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                color = if (relay.isSource) RelayColors.SourceBg else RelayColors.PrimaryContainer,
                                shape = RoundedCornerShape(5.dp)
                            ) {
                                Text(
                                    text = relay.hierarchy.ifEmpty { relay.voltage },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (relay.isSource) RelayColors.SourceText else RelayColors.OnPrimaryContainer,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Text(
                                text = relay.voltage,
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.OnSurfaceVariant,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "· CT ${fmtNum(relay.ctA, 0, "A")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.OnSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = relay.feeder,
                            style = MaterialTheme.typography.titleSmall,
                            color = RelayColors.OnSurface,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Upstream: ${relay.upstreamRef} · ${relay.curve}",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row {
                        IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Edit,
                                contentDescription = "Edit",
                                tint = RelayColors.OnSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = "Delete",
                                tint = RelayColors.FailText.copy(alpha = 0.75f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // OC Metrics & Checks
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricCell("OC PU", fmtNum(relay.ocPickupA, 1, "A"), modifier = Modifier.weight(1f))
                    MetricCell("OC TMS", fmtNum(relay.ocTms, 4), modifier = Modifier.weight(1f))
                    MetricCell(
                        "OC HS",
                        fmtNum(relay.ocInstA, 0, "A"),
                        highlightColor = if (relay.ocHsCheck100ms.contains("FAIL")) RelayColors.FailText else null,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCell(
                        "Rec OC <=",
                        fmtNum(relay.recOcHsLimitA, 0, "A"),
                        highlightColor = RelayColors.Primary,
                        modifier = Modifier.weight(1f)
                    )
                }

                // EF Metrics & Checks
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricCell("EF PU", fmtNum(relay.efPickupA, 1, "A"), modifier = Modifier.weight(1f))
                    MetricCell("EF TMS", fmtNum(relay.efTms, 4), modifier = Modifier.weight(1f))
                    MetricCell(
                        "EF HS",
                        fmtNum(relay.efInstA, 0, "A"),
                        highlightColor = if (relay.efHsCheck100ms.contains("FAIL")) RelayColors.FailText else null,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCell(
                        "Rec EF <=",
                        fmtNum(relay.recEfHsLimitA, 0, "A"),
                        highlightColor = RelayColors.Primary,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (relay.maxNgrEfA != null) {
                    Text(
                        text = "NGR Max EF Current: ${fmtNum(relay.maxNgrEfA, 0, "A")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = RelayColors.NgrPurple,
                        fontWeight = FontWeight.Medium
                    )
                }

                HorizontalDivider(color = RelayColors.SurfaceVariant)

                // Status pills (OC + EF)
                if (relay.isSource) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            text = "SOURCE (MPPTCL Ref)",
                            isPass = true,
                            isNeutral = true
                        )
                        StatusPill(
                            text = "OC/EF Ref OK",
                            isPass = true,
                            isNeutral = true
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = "OC HS: ${relay.ocHsCheck100ms}",
                            isPass = relay.ocHsCheck100ms.contains("PASS", ignoreCase = true),
                            isNeutral = relay.ocHsCheck100ms.startsWith("N/A", ignoreCase = true),
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        StatusPill(
                            text = "OC TMS: ${relay.ocTmsCheck}",
                            isPass = relay.ocTmsCheck.contains("PASS", ignoreCase = true),
                            isNeutral = relay.ocTmsCheck.startsWith("N/A", ignoreCase = true)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = "EF HS: ${relay.efHsCheck100ms}",
                            isPass = relay.efHsCheck100ms.contains("PASS", ignoreCase = true),
                            isNeutral = relay.efHsCheck100ms.startsWith("N/A", ignoreCase = true),
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        StatusPill(
                            text = "EF TMS: ${relay.efTmsCheck}",
                            isPass = relay.efTmsCheck.contains("PASS", ignoreCase = true),
                            isNeutral = relay.efTmsCheck.startsWith("N/A", ignoreCase = true)
                        )
                    }
                }

                if (relay.auditNote.isNotBlank()) {
                    Text(
                        text = relay.auditNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            relay.isFailed -> RelayColors.FailText
                            relay.isSource -> RelayColors.SourceText
                            else -> RelayColors.OnSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyAuditState(
    onLoadSample: () -> Unit,
    onGoToImport: () -> Unit,
    onAddRelay: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(RelayColors.PrimaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Bolt,
                contentDescription = null,
                tint = RelayColors.Primary,
                modifier = Modifier.size(40.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Offline Relay Database is Empty",
            style = MaterialTheme.typography.titleLarge,
            color = RelayColors.OnSurface
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Start by adding your substation's 33kV Incoming relay (auto-graded against MPPTCL 400/1A defaults), import a CSV, or load sample substations.",
            style = MaterialTheme.typography.bodyMedium,
            color = RelayColors.OnSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAddRelay, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Start with 33kV Incoming Relay")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onLoadSample, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Bolt, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Load Sample Substations (Offline)")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onGoToImport, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.UploadFile, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Import CSV / Form Responses")
        }
    }
}
