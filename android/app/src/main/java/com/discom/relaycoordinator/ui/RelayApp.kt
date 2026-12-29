package com.discom.relaycoordinator.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.ui.components.OfflineStatusBadge
import com.discom.relaycoordinator.ui.screens.AuditScreen
import com.discom.relaycoordinator.ui.screens.DataSyncScreen
import com.discom.relaycoordinator.ui.screens.MarginAnalyticsScreen
import com.discom.relaycoordinator.ui.screens.RelayEditorDialog
import com.discom.relaycoordinator.ui.screens.TccPlotScreen
import com.discom.relaycoordinator.ui.theme.RelayColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelayCoordinatorApp(viewModel: RelayViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showEditor by remember { mutableStateOf(false) }
    var editingRelay by remember { mutableStateOf<RelayRecord?>(null) }

    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCsvFromUri(uri)
    }

    var pendingExportDivision by remember { mutableStateOf<String?>(null) }
    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) viewModel.exportRelaysToUri(uri, pendingExportDivision)
    }

    LaunchedEffect(uiState.statusMessage, uiState.errorMessage) {
        uiState.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessages()
        } ?: uiState.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessages()
        }
    }

    val navItems = listOf(
        Triple("Audit", Icons.Filled.Bolt, 0),
        Triple("TCC Plot", Icons.AutoMirrored.Filled.ShowChart, 1),
        Triple("Analytics", Icons.Filled.Analytics, 2),
        Triple("Data", Icons.Filled.Storage, 3)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "DISCOM Relay Coordinator",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = RelayColors.OnPrimary
                        )
                        Text(
                            "MPPTCL → 33kV → PTR → 11kV Grading",
                            style = MaterialTheme.typography.labelSmall,
                            color = RelayColors.OnPrimary.copy(alpha = 0.85f)
                        )
                    }
                },
                actions = {
                    OfflineStatusBadge(
                        isOnline = uiState.isOnline,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = RelayColors.Primary
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = RelayColors.Surface) {
                navItems.forEach { (label, icon, idx) ->
                    NavigationBarItem(
                        selected = uiState.activeTab == idx,
                        onClick = {
                            viewModel.refreshConnectivity()
                            viewModel.setActiveTab(idx)
                        },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) }
                    )
                }
            }
        },
        floatingActionButton = {
            if (uiState.activeTab == 0) {
                FloatingActionButton(
                    onClick = {
                        editingRelay = null
                        showEditor = true
                    },
                    containerColor = RelayColors.Secondary,
                    contentColor = RelayColors.OnSecondary
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add Relay")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = RelayColors.Background
    ) { innerPadding ->
        when (uiState.activeTab) {
            0 -> AuditScreen(
                uiState = uiState,
                onAddRelay = {
                    editingRelay = null
                    showEditor = true
                },
                onEditRelay = { rec ->
                    editingRelay = rec
                    showEditor = true
                },
                onDeleteRelay = { rec -> viewModel.deleteRelay(rec) },
                onUpdateSubstationUpstream = { ss, upstream ->
                    viewModel.updateSubstationUpstream(ss, upstream)
                },
                onLoadSample = { viewModel.loadSampleData(replace = true) },
                onGoToImport = { viewModel.setActiveTab(3) },
                modifier = Modifier.padding(innerPadding)
            )
            1 -> TccPlotScreen(
                uiState = uiState,
                onEvaluateTccCurves = { relays, baseV, ft, sampleI, showMpptcl ->
                    viewModel.evaluateTccCurves(relays, baseV, ft, sampleI, showMpptcl)
                },
                modifier = Modifier.padding(innerPadding)
            )
            2 -> MarginAnalyticsScreen(
                uiState = uiState,
                onCalculate = { up, down, marginMs ->
                    viewModel.calculateMargin(up, down, marginMs)
                },
                onMarginChanged = { viewModel.updateMarginMs(it) },
                onJumpToPlot = { viewModel.setActiveTab(1) },
                onShareAnalytics = { viewModel.shareAnalyticsCsv(context) },
                onClearHistory = { viewModel.clearAnalyticsHistory() },
                modifier = Modifier.padding(innerPadding)
            )
            3 -> DataSyncScreen(
                uiState = uiState,
                onPickCsvImport = {
                    importCsvLauncher.launch(arrayOf("text/*", "text/csv", "application/csv", "application/octet-stream"))
                },
                onExportCsv = { div ->
                    pendingExportDivision = div
                    exportCsvLauncher.launch("discom_relay_database.csv")
                },
                onShareCsv = { div -> viewModel.shareRelaysCsv(context, div) },
                onFetchPublicSheet = { url, tab -> viewModel.fetchFromPublicSheet(url, tab) },
                onCommitStaged = { replace ->
                    viewModel.commitStagedImport(replace)
                    viewModel.setActiveTab(0)
                },
                onClearStaged = { viewModel.clearStagedImport() },
                onStagedDivisionChange = { viewModel.selectStagedDivision(it) },
                onStagedSubstationChange = { viewModel.selectStagedSubstation(it) },
                onCheckOtaUpdate = { url -> viewModel.checkForOtaUpdate(url) },
                onResetOtaToBundled = { viewModel.resetOtaToBundled() },
                onLoadSample = { replace ->
                    viewModel.loadSampleData(replace)
                    viewModel.setActiveTab(0)
                },
                onClearDatabase = { viewModel.clearDatabase() },
                modifier = Modifier.padding(innerPadding)
            )
        }
    }

    if (showEditor) {
        RelayEditorDialog(
            initial = editingRelay,
            existingRelays = uiState.relays,
            workflow = uiState.workflow,
            onDismiss = { showEditor = false },
            onSave = { rec, dir, refName ->
                viewModel.saveRelay(rec, dir, refName)
                showEditor = false
            }
        )
    }
}
