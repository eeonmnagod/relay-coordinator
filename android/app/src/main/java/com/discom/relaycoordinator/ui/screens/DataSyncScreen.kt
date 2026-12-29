package com.discom.relaycoordinator.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.ota.OtaConfigHolder
import com.discom.relaycoordinator.ui.MainUiState
import com.discom.relaycoordinator.ui.components.DropdownField
import com.discom.relaycoordinator.ui.components.SectionHeader
import com.discom.relaycoordinator.ui.components.StatusPill
import com.discom.relaycoordinator.ui.theme.RelayColors

@Composable
fun DataSyncScreen(
    uiState: MainUiState,
    onPickCsvImport: () -> Unit,
    onExportCsv: (String?) -> Unit,
    onShareCsv: (String?) -> Unit,
    onFetchPublicSheet: (String, String) -> Unit,
    onCommitStaged: (Boolean) -> Unit,
    onClearStaged: () -> Unit,
    onStagedDivisionChange: (String) -> Unit,
    onStagedSubstationChange: (String) -> Unit,
    onCheckOtaUpdate: (String) -> Unit,
    onResetOtaToBundled: () -> Unit,
    onLoadSample: (Boolean) -> Unit,
    onClearDatabase: () -> Unit,
    modifier: Modifier = Modifier
) {
    var sheetUrl by remember(uiState.sheetUrl) { mutableStateOf(uiState.sheetUrl) }
    var sheetTab by remember(uiState.sheetTab) { mutableStateOf(uiState.sheetTab) }
    var manifestUrl by remember(uiState.otaStatus.manifestUrl) { mutableStateOf(uiState.otaStatus.manifestUrl) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Staged Import Preview Card
        if (uiState.stagedRelays.isNotEmpty()) {
            val divs = remember(uiState.stagedRelays) {
                uiState.stagedRelays.map { it.division }.filter { it.isNotBlank() }.distinct().sorted()
            }
            val divFiltered = remember(uiState.stagedRelays, uiState.stagedDivision) {
                if (uiState.stagedDivision.isBlank()) uiState.stagedRelays
                else uiState.stagedRelays.filter { it.division == uiState.stagedDivision }
            }
            val sss = remember(divFiltered) {
                listOf("ALL SUBSTATIONS") + divFiltered.map { it.substation }.distinct().sorted()
            }
            val finalCount = remember(divFiltered, uiState.stagedSubstation) {
                if (uiState.stagedSubstation == "ALL SUBSTATIONS") divFiltered.size
                else divFiltered.count { it.substation == uiState.stagedSubstation }
            }

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = RelayColors.PassBg),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Import Preview: ${uiState.stagedSourceLabel ?: "CSV"}",
                            style = MaterialTheme.typography.titleSmall,
                            color = RelayColors.PassText,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(onClick = onClearStaged) { Text("Discard") }
                    }
                    if (divs.isNotEmpty()) {
                        DropdownField(
                            label = "Division",
                            options = divs,
                            selected = uiState.stagedDivision.ifEmpty { divs.first() },
                            onSelected = onStagedDivisionChange
                        )
                    }
                    DropdownField(
                        label = "Substation",
                        options = sss,
                        selected = uiState.stagedSubstation,
                        onSelected = onStagedSubstationChange
                    )
                    Text(
                        "Matching feeders to save offline: $finalCount",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = RelayColors.PassText
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onCommitStaged(true) }, modifier = Modifier.weight(1f)) {
                            Text("Replace & Audit")
                        }
                        OutlinedButton(onClick = { onCommitStaged(false) }, modifier = Modifier.weight(1f)) {
                            Text("Append & Audit")
                        }
                    }
                }
            }
        }

        // Over-The-Air (OTA) Live Rules & Engine Card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader("Over-The-Air (OTA) Engine & Rules", modifier = Modifier.weight(1f))
                    StatusPill(
                        text = "v${uiState.otaStatus.bundleVersion} · ${uiState.otaStatus.source}",
                        isPass = uiState.otaStatus.engineActive,
                        isNeutral = !uiState.otaStatus.engineActive
                    )
                }

                Text(
                    "Future updates to relay curves, MPPTCL defaults, thresholds, hierarchy rules, and calculation formulas sync automatically from GitHub when online and remain cached for 100% offline use — no APK/Play Store update required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = RelayColors.OnSurfaceVariant
                )

                Text(
                    "Commit: ${uiState.otaStatus.sourceCommit} · JS Engine: ${if (uiState.otaStatus.engineActive) "Active" else "Kotlin Fallback"}\nLast checked: ${uiState.otaStatus.lastCheckedLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = RelayColors.Primary,
                    fontWeight = FontWeight.Medium
                )

                OutlinedTextField(
                    value = manifestUrl,
                    onValueChange = { manifestUrl = it },
                    label = { Text("GitHub OTA Manifest URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onCheckOtaUpdate(manifestUrl) },
                        enabled = !uiState.isOtaBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (uiState.isOtaBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Filled.CloudSync, contentDescription = null)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (uiState.isOtaBusy) "Checking…" else "Check OTA")
                    }
                    OutlinedButton(
                        onClick = onResetOtaToBundled,
                        enabled = !uiState.isOtaBusy,
                        modifier = Modifier.weight(0.7f)
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }
        }

        // Offline CSV Import / Export Card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SectionHeader("Offline CSV Import & Export")
                Text(
                    "Works 100% offline. Imports both saved DISCOM CSV files and raw Google Form 'Form Responses 1' CSV exports (with automatic O→0 typo cleanup & keyword column matching).",
                    style = MaterialTheme.typography.bodySmall,
                    color = RelayColors.OnSurfaceVariant
                )

                Button(onClick = onPickCsvImport, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Import CSV File (Offline)")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onExportCsv(null) },
                        enabled = uiState.relays.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Save CSV")
                    }
                    OutlinedButton(
                        onClick = { onShareCsv(null) },
                        enabled = uiState.relays.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Share CSV")
                    }
                }
            }
        }

        // Optional Online Google Sheets Fetch
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader("Optional Google Sheets Sync", modifier = Modifier.weight(1f))
                    Text(
                        if (uiState.isOnline) "Online" else "Offline",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (uiState.isOnline) RelayColors.PassText else RelayColors.WarnText,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    "Last synced: ${uiState.lastSyncLabel}\nFetch any publicly viewable tab as CSV and cache it locally for offline field use. For private sheets, export a CSV on desktop and use Import CSV above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = RelayColors.OnSurfaceVariant
                )
                OutlinedTextField(
                    value = sheetUrl,
                    onValueChange = { sheetUrl = it },
                    label = { Text("Google Sheet URL or ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sheetTab,
                    onValueChange = { sheetTab = it },
                    label = { Text("Tab Name") },
                    placeholder = { Text("Form Responses 1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onFetchPublicSheet(sheetUrl, sheetTab) },
                    enabled = !uiState.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (uiState.isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Filled.CloudDownload, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (uiState.isBusy) "Fetching…" else "Fetch Tab & Cache Offline")
                }
            }
        }

        // Local Database Maintenance
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SectionHeader("Local SQLite Database (${uiState.relays.size} relays)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onLoadSample(true) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Bolt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Load Sample")
                    }
                    OutlinedButton(
                        onClick = { confirmClear = true },
                        enabled = uiState.relays.isNotEmpty(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RelayColors.FailText),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Clear All")
                    }
                }
            }
        }

        // Offline Engineering Reference Card (live from active OTA config!)
        val cfg = OtaConfigHolder.current
        val mp = RelaySchema.MPPTCL_DEFAULT_RELAY
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SectionHeader("Engineering Formula Reference (OTA v${uiState.otaStatus.bundleVersion})")
                HorizontalDivider(color = RelayColors.SurfaceVariant)
                RefLine("IDMT Curves", "t = (k / (PSM^${cfg.defaultCurveExponent} − 1)) × TMS")
                cfg.curveConstants.forEach { (name, k) ->
                    RefLine("$name (k)", k.toString())
                }
                RefLine("PTR Full Load I_FL", "(MVA × 10⁶) / (√3 × V_LL)")
                RefLine("Max 3Ph SC Fault", "I_FL / (%Z / 100)")
                RefLine("Max NGR EF Current", "(V_LL / √3) / R_NGR")
                RefLine("Rec. 51G/EF Pickup", "${(cfg.efPickupRatio * 100).toInt()}% × Max NGR EF (or ${(cfg.efPickupRatio * 100).toInt()}% CT)")
                RefLine(
                    "MPPTCL Default Source",
                    "${mp.voltage} | CT ${mp.ctA?.toInt() ?: 400}/1A | OC ${mp.ocPickupA?.toInt() ?: 300}A, EF ${mp.efPickupA?.toInt() ?: 80}A | TMS ${mp.ocTms}"
                )
                RefLine("Hierarchy Tiers", "0: 132kV Source → 1: 33kV Incoming → 2a: 33kV Outgoing / 2b: 33kV PTR → 3: 11kV Main PTR → 4: 11kV Feeder")
                RefLine("Hard Ceiling Rule", "min(${(cfg.defaultMarginSec * 1000).toInt()}ms convergence, Upstream HS / ratio, PTR %Z or NGR limit)")
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear Local Database?") },
            text = { Text("This deletes all ${uiState.relays.size} saved relays from this device. Export a CSV first if you want a backup.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearDatabase()
                        confirmClear = false
                    }
                ) {
                    Text("Clear All", color = RelayColors.FailText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RefLine(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(RelayColors.Background, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = RelayColors.Primary, fontWeight = FontWeight.Bold)
        Text(value, style = MaterialTheme.typography.bodySmall, color = RelayColors.OnSurface)
    }
}
