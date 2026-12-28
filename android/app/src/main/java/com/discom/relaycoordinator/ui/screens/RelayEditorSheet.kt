package com.discom.relaycoordinator.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.discom.relaycoordinator.data.EntryDirection
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.domain.RelayEngine
import com.discom.relaycoordinator.domain.RelayParsers
import com.discom.relaycoordinator.ui.WorkflowState
import com.discom.relaycoordinator.ui.components.DropdownField
import com.discom.relaycoordinator.ui.components.SectionHeader
import com.discom.relaycoordinator.ui.components.fmtNum
import com.discom.relaycoordinator.ui.theme.RelayColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelayEditorDialog(
    initial: RelayRecord?,
    existingRelays: List<RelayRecord>,
    workflow: WorkflowState,
    onDismiss: () -> Unit,
    onSave: (record: RelayRecord, entryDirection: EntryDirection, refRelayName: String) -> Unit
) {
    val isEditing = initial != null && initial.id > 0L

    var division by remember { mutableStateOf(initial?.division ?: workflow.division) }
    var substation by remember { mutableStateOf(initial?.substation ?: workflow.substation) }
    var relayRole by remember {
        mutableStateOf(
            if (isEditing && initial!!.hierarchy.isNotBlank()) initial.hierarchy else workflow.role
        )
    }
    var voltage by remember {
        mutableStateOf(
            initial?.voltage ?: RelaySchema.ROLE_VOLTAGE_DEFAULT[workflow.role] ?: "33 kV"
        )
    }
    var entryDirection by remember {
        mutableStateOf(
            if (existingRelays.any { it.substation.uppercase() == workflow.substation.uppercase() }) {
                EntryDirection.DOWNSTREAM
            } else {
                EntryDirection.NEW_ROOT
            }
        )
    }

    var feeder by remember { mutableStateOf(initial?.feeder ?: "") }
    var ctStr by remember { mutableStateOf(initial?.ctA?.toString() ?: "") }
    var curve by remember { mutableStateOf(initial?.curve ?: "1.3 Sec curve") }

    var ptrMvaStr by remember { mutableStateOf(initial?.ptrMva?.toString() ?: "") }
    var ptrZStr by remember { mutableStateOf(initial?.ptrZPct?.toString() ?: "") }
    var ptrNgrStr by remember { mutableStateOf(initial?.ptrNgrOhms?.toString() ?: "") }

    var ocPickupStr by remember { mutableStateOf(initial?.ocPickupA?.toString() ?: "") }
    var ocTmsStr by remember { mutableStateOf(initial?.ocTms?.toString() ?: "") }
    var ocInstStr by remember { mutableStateOf(initial?.ocInstA?.toString() ?: "") }

    var efPickupStr by remember { mutableStateOf(initial?.efPickupA?.toString() ?: "") }
    var efTmsStr by remember { mutableStateOf(initial?.efTms?.toString() ?: "") }
    var efInstStr by remember { mutableStateOf(initial?.efInstA?.toString() ?: "") }

    var formError by remember { mutableStateOf<String?>(null) }

    val ssClean = substation.trim().uppercase()
    val sameSsRelays = remember(existingRelays, ssClean, initial?.id) {
        existingRelays.filter {
            it.substation.uppercase() == ssClean && !(isEditing && it.id == initial?.id)
        }
    }
    val existingFeeders = remember(sameSsRelays) { sameSsRelays.map { it.feeder } }

    var refRelayName by remember(existingFeeders) {
        mutableStateOf(
            when {
                isEditing && initial!!.parentRelay.isNotBlank() && initial.parentRelay in existingFeeders ->
                    initial.parentRelay
                workflow.parent in existingFeeders -> workflow.parent
                existingFeeders.isNotEmpty() -> existingFeeders.last()
                else -> "Root / Source"
            }
        )
    }

    var explicitParentEdit by remember(existingFeeders) {
        mutableStateOf(
            if (isEditing && initial!!.parentRelay.isNotBlank()) initial.parentRelay else "Root / Source"
        )
    }

    // Live PTR calculation preview
    val ctVal = RelayParsers.parseCtPrimary(ctStr)
    val ptrMvaVal = RelayParsers.cleanNumericField(ptrMvaStr)
    val ptrZVal = RelayParsers.cleanNumericField(ptrZStr)
    val ptrNgrVal = RelayParsers.cleanNumericField(ptrNgrStr)
    val vNum = RelayParsers.parseVoltage(voltage)
    val ptrPreview = remember(vNum, ptrMvaVal, ptrZVal, ptrNgrVal, ctVal) {
        RelayEngine.calculatePtrNgrAndSc(vNum, ptrMvaVal, ptrZVal, ptrNgrVal, ctVal)
    }

    val roleOptions = if (isEditing || relayRole == "0. 132kV Source") {
        RelaySchema.ALL_HIERARCHY_OPTIONS
    } else {
        RelaySchema.ROLE_OPTIONS
    }

    fun submitForm() {
        val ss = substation.trim().uppercase()
        val fd = feeder.trim()
        val ct = RelayParsers.parseCtPrimary(ctStr)
        if (ss.isEmpty() || fd.isEmpty() || ct == null || ct <= 0.0) {
            formError = "Please enter Substation, Feeder/Bay Name, and valid CT Rating (Primary A)."
            return
        }
        formError = null
        val effectiveDir = if (existingFeeders.isEmpty() && !isEditing) EntryDirection.NEW_ROOT else entryDirection
        val effectiveParent = if (isEditing) {
            explicitParentEdit
        } else {
            if (effectiveDir == EntryDirection.DOWNSTREAM) refRelayName else "Root / Source"
        }
        val rec = RelayRecord(
            id = initial?.id ?: 0L,
            division = division.trim().ifEmpty { "General" },
            substation = ss,
            feeder = fd,
            voltage = voltage,
            ctA = ct,
            curve = curve,
            ptrMva = RelayParsers.cleanNumericField(ptrMvaStr),
            ptrZPct = RelayParsers.cleanNumericField(ptrZStr),
            ptrNgrOhms = RelayParsers.cleanNumericField(ptrNgrStr),
            maxNgrEfA = ptrPreview.maxEfCurrentA,
            ocPickupA = RelayParsers.cleanNumericField(ocPickupStr),
            ocTms = RelayParsers.cleanNumericField(ocTmsStr),
            ocInstA = RelayParsers.cleanNumericField(ocInstStr),
            efPickupA = RelayParsers.cleanNumericField(efPickupStr),
            efTms = RelayParsers.cleanNumericField(efTmsStr),
            efInstA = RelayParsers.cleanNumericField(efInstStr),
            hierarchy = relayRole,
            parentRelay = effectiveParent
        )
        onSave(rec, effectiveDir, if (isEditing) explicitParentEdit else refRelayName)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                if (isEditing) "Edit Relay Setting" else "Add Relay (Guided Entry)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "Stage: $relayRole",
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.Primary
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    },
                    actions = {
                        TextButton(onClick = { submitForm() }) {
                            Icon(Icons.Filled.Save, contentDescription = null)
                            Text(" Save", fontWeight = FontWeight.Bold)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = RelayColors.Surface)
                )
            },
            containerColor = RelayColors.Background
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (formError != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = RelayColors.FailBg),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            formError!!,
                            color = RelayColors.FailText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // Section 1: Division & Substation
                FormSectionCard(title = "1. Division & Substation") {
                    OutlinedTextField(
                        value = division,
                        onValueChange = { division = it },
                        label = { Text("Division Name (Target Sheet Tab)") },
                        placeholder = { Text("e.g. Chaurai") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = substation,
                        onValueChange = { substation = it },
                        label = { Text("Substation Name *") },
                        placeholder = { Text("e.g. CHAURAI") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Section 2: Hierarchy & Position (Up / Down)
                FormSectionCard(title = "2. Hierarchy & Position (Up / Down)") {
                    if (isEditing) {
                        val parentOptions = listOf("Root / Source") + existingFeeders
                        DropdownField(
                            label = "Parent Relay (Local in ${ssClean.ifEmpty { "S/S" }})",
                            options = parentOptions,
                            selected = if (explicitParentEdit in parentOptions) explicitParentEdit else "Root / Source",
                            onSelected = { explicitParentEdit = it },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (existingFeeders.isNotEmpty()) {
                        val dirOptions = EntryDirection.entries.map { it.label }
                        DropdownField(
                            label = "Next Entry Position",
                            options = dirOptions,
                            selected = entryDirection.label,
                            onSelected = { chosen ->
                                entryDirection = EntryDirection.entries.first { it.label == chosen }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (entryDirection != EntryDirection.NEW_ROOT) {
                            DropdownField(
                                label = "Reference Relay in ${ssClean.ifEmpty { "Substation" }}",
                                options = existingFeeders,
                                selected = if (refRelayName in existingFeeders) refRelayName else existingFeeders.last(),
                                onSelected = { refRelayName = it },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (entryDirection == EntryDirection.UPSTREAM) {
                            Text(
                                "Note: '$refRelayName' will be automatically re-linked as a child of this new relay.",
                                style = MaterialTheme.typography.labelSmall,
                                color = RelayColors.Primary
                            )
                        }
                    } else {
                        Text(
                            "Start with 33kV Incoming for this substation (graded against MPPTCL Default or selected upstream S/S).",
                            style = MaterialTheme.typography.bodySmall,
                            color = RelayColors.SourceText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(RelayColors.SourceBg, RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        )
                    }

                    DropdownField(
                        label = "Relay Protection Stage",
                        options = roleOptions,
                        selected = relayRole,
                        onSelected = { chosen ->
                            relayRole = chosen
                            RelaySchema.ROLE_VOLTAGE_DEFAULT[chosen]?.let { voltage = it }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!isEditing && existingFeeders.isNotEmpty()) {
                        val incoming = sameSsRelays.firstOrNull {
                            it.hierarchy.contains("33kV Incoming")
                        }?.feeder
                        OutlinedButton(
                            onClick = {
                                relayRole = "2b. 33kV PTR Protection"
                                voltage = "33 kV"
                                entryDirection = EntryDirection.DOWNSTREAM
                                if (incoming != null) refRelayName = incoming
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.CallSplit, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Start Another 33kV PTR Bank")
                        }
                    }

                    OutlinedTextField(
                        value = feeder,
                        onValueChange = { feeder = it },
                        label = { Text("Feeder / Bay Name *") },
                        placeholder = { Text("e.g. 33kV PTR-1 or 11kV Main PTR-1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DropdownField(
                            label = "Voltage",
                            options = RelaySchema.VOLTAGE_OPTIONS,
                            selected = voltage,
                            onSelected = { voltage = it },
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ctStr,
                            onValueChange = { ctStr = it },
                            label = { Text("CT Primary (A) *") },
                            placeholder = { Text("400 or 400/1") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    DropdownField(
                        label = "IDMT Curve Type",
                        options = RelayEngine.CURVE_CONSTANTS.keys.toList(),
                        selected = curve,
                        onSelected = { curve = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Section 3: PTR Impedance & NGR
                FormSectionCard(title = "3. PTR Impedance & NGR (Optional)") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = ptrMvaStr,
                            onValueChange = { ptrMvaStr = it },
                            label = { Text("PTR MVA") },
                            placeholder = { Text("5.0") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ptrZStr,
                            onValueChange = { ptrZStr = it },
                            label = { Text("PTR %Z") },
                            placeholder = { Text("7.15") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ptrNgrStr,
                            onValueChange = { ptrNgrStr = it },
                            label = { Text("NGR (Ω)") },
                            placeholder = { Text("12.0") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (ptrPreview.max3phScA != null || ptrPreview.maxEfCurrentA != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFEFF6FF), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Filled.Info, contentDescription = null, tint = RelayColors.Primary)
                                Text(
                                    "Live PTR Fault Preview",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = RelayColors.Primary
                                )
                            }
                            ptrPreview.max3phScA?.let {
                                Text(
                                    "Max 3Ph Fault (%Z): ${fmtNum(it, 1, "A")} (I_FL: ${fmtNum(ptrPreview.iFlAmps, 1, "A")})",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            ptrPreview.maxEfCurrentA?.let {
                                Text(
                                    "Max NGR EF Current: ${fmtNum(it, 1, "A")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Rec. 51G/EF Pickup (20%): ${fmtNum(ptrPreview.recEfPickupA, 2, "A")} (${fmtNum(ptrPreview.plugSettingPct, 1)}% CT)",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(
                                    onClick = {
                                        efPickupStr = ptrPreview.recEfPickupA?.toString() ?: efPickupStr
                                    }
                                ) {
                                    Text("Apply Rec. EF Pickup (${fmtNum(ptrPreview.recEfPickupA, 1, "A")})")
                                }
                            }
                        }
                    }
                }

                // Section 4: Phase Overcurrent (OC)
                FormSectionCard(title = "4. Phase Overcurrent (OC)") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = ocPickupStr,
                            onValueChange = { ocPickupStr = it },
                            label = { Text("Pick-up (A)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ocTmsStr,
                            onValueChange = { ocTmsStr = it },
                            label = { Text("OC TMS") },
                            placeholder = { Text("0.1000") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = ocInstStr,
                        onValueChange = { ocInstStr = it },
                        label = { Text("OC Inst / High-Set (A) [Optional]") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Section 5: Earth Fault (EF)
                FormSectionCard(title = "5. Earth Fault (EF)") {
                    if (relayRole == "2b. 33kV PTR Protection") {
                        Text(
                            "Stored for record; 33kV PTR EF is not coordinated vs. 33kV In / MPPTCL (Delta side).",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.Primary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = efPickupStr,
                            onValueChange = { efPickupStr = it },
                            label = { Text("Pick-up (A)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = efTmsStr,
                            onValueChange = { efTmsStr = it },
                            label = { Text("EF TMS") },
                            placeholder = { Text("0.0800") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = efInstStr,
                        onValueChange = { efInstStr = it },
                        label = { Text("EF Inst / High-Set (A) [Optional]") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Tip: Field-style typos like 'O.03' or '120%' are cleaned automatically on save.",
                        style = MaterialTheme.typography.labelSmall,
                        color = RelayColors.OnSurfaceVariant
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = { submitForm() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isEditing) "Update & Audit" else "Save & Advance")
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun FormSectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = RelayColors.Surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SectionHeader(title)
            HorizontalDivider(color = RelayColors.SurfaceVariant)
            content()
        }
    }
}
