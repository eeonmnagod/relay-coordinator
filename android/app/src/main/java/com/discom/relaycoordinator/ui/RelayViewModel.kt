package com.discom.relaycoordinator.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.discom.relaycoordinator.data.AnalyticsRecord
import com.discom.relaycoordinator.data.EntryDirection
import com.discom.relaycoordinator.data.FaultType
import com.discom.relaycoordinator.data.HighSetResult
import com.discom.relaycoordinator.data.MarginOverlay
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelayRepository
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.data.SampleData
import com.discom.relaycoordinator.data.SheetCsvClient
import com.discom.relaycoordinator.domain.CsvCodec
import com.discom.relaycoordinator.domain.RelayEngine
import com.discom.relaycoordinator.domain.RelayParsers
import com.discom.relaycoordinator.ota.JsTccCurve
import com.discom.relaycoordinator.ota.OtaCheckOutcome
import com.discom.relaycoordinator.ota.OtaConfigHolder
import com.discom.relaycoordinator.ota.OtaManager
import com.discom.relaycoordinator.ota.OtaStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MarginComputationUi(
    val upstreamLabel: String,
    val downstreamLabel: String,
    val marginMs: Int,
    val transRatio: Double,
    val sameVoltage: Boolean,
    val ocResult: HighSetResult,
    val efResult: HighSetResult,
    val practicalEfLimitA: Double?,
    val efConstrainedByOc: Boolean
)

data class WorkflowState(
    val division: String = "Chaurai",
    val substation: String = "CHAURAI",
    val role: String = "1. 33kV Incoming",
    val parent: String = "Root / Source"
)

data class MainUiState(
    val relays: List<RelayRecord> = emptyList(),
    val analyticsHistory: List<AnalyticsRecord> = emptyList(),
    val ssUpstreamMap: Map<String, String> = emptyMap(),
    val workflow: WorkflowState = WorkflowState(),
    val marginMs: Int = 100,
    val isOnline: Boolean = false,
    val lastSyncLabel: String = "Never (Offline only)",
    val sheetUrl: String = "",
    val sheetTab: String = "Form Responses 1",
    // Over-The-Air (OTA) status
    val otaStatus: OtaStatus = OtaStatus(),
    val isOtaBusy: Boolean = false,
    // Import staging (offline CSV or optional online fetch)
    val stagedSourceLabel: String? = null,
    val stagedRelays: List<RelayRecord> = emptyList(),
    val stagedDivision: String = "",
    val stagedSubstation: String = "ALL SUBSTATIONS",
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    // Margin Analytics & TCC overlay
    val lastMargin: MarginComputationUi? = null,
    val marginOverlay: MarginOverlay? = null,
    // Active tab index: 0=Audit, 1=Plot, 2=Analytics, 3=Data
    val activeTab: Int = 0
) {
    val totalCount: Int get() = relays.size
    val ocHsFailCount: Int get() = relays.count { it.ocHsCheck100ms.contains("FAIL", ignoreCase = true) }
    val ocTmsFailCount: Int get() = relays.count { it.ocTmsCheck.contains("FAIL", ignoreCase = true) }
    val efHsFailCount: Int get() = relays.count { it.efHsCheck100ms.contains("FAIL", ignoreCase = true) }
    val efTmsFailCount: Int get() = relays.count { it.efTmsCheck.contains("FAIL", ignoreCase = true) }
    val substations: List<String> get() = relays.map { it.substation }.distinct().sorted()
    val divisions: List<String> get() = relays.map { it.division }.filter { it.isNotBlank() }.distinct().sorted()

    val candidateUpstream33kv: List<String>
        get() = relays
            .filter { RelayParsers.parseVoltage(it.voltage) >= 30.0 }
            .map { it.crossSubstationKey }
}

class RelayViewModel(application: Application) : AndroidViewModel(application) {

    private val otaManager = OtaManager(application)
    private val repo = RelayRepository(application, otaManager.jsEvaluator)
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // 1. Always initialize offline OTA bundle first (0 network needed)
            val initialOta = otaManager.initializeOfflineBundle()
            val defaultMargin = RelaySchema.DEFAULT_MARGIN_MS
            val savedMap = repo.ssUpstreamMap
            val loaded = repo.loadAuditedRelays(savedMap, defaultMargin / 1000.0)
            val history = repo.loadAnalyticsHistory()
            val online = checkNetworkConnected()

            _uiState.update {
                it.copy(
                    relays = loaded,
                    analyticsHistory = history,
                    ssUpstreamMap = savedMap,
                    marginMs = defaultMargin,
                    isOnline = online,
                    otaStatus = initialOta,
                    sheetUrl = repo.sheetUrl,
                    sheetTab = repo.lastTab,
                    lastSyncLabel = repo.lastSyncLabel
                )
            }

            // 2. Silently check GitHub for newer OTA rules/engine in background when online
            if (online) {
                when (val outcome = otaManager.checkAndApplyUpdate(force = false)) {
                    is OtaCheckOutcome.Updated -> {
                        val newMarginMs = RelaySchema.DEFAULT_MARGIN_MS
                        val reaudited = repo.loadAuditedRelays(repo.ssUpstreamMap, newMarginMs / 1000.0)
                        _uiState.update {
                            it.copy(
                                otaStatus = outcome.status,
                                relays = reaudited,
                                marginMs = newMarginMs,
                                sheetUrl = repo.sheetUrl,
                                statusMessage = "OTA updated to v${outcome.status.bundleVersion} (${outcome.status.sourceCommit}) — no app update needed."
                            )
                        }
                    }
                    is OtaCheckOutcome.AlreadyLatest -> {
                        _uiState.update { it.copy(otaStatus = outcome.status) }
                    }
                    is OtaCheckOutcome.Failed -> {
                        // Silent on background startup; local offline bundle continues seamlessly
                    }
                }
            }
        }
    }

    fun refreshConnectivity() {
        _uiState.update { it.copy(isOnline = checkNetworkConnected()) }
    }

    private fun checkNetworkConnected(): Boolean {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun setActiveTab(index: Int) {
        _uiState.update { it.copy(activeTab = index) }
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun checkForOtaUpdate(manifestUrl: String? = null) {
        if (!manifestUrl.isNullOrBlank()) {
            otaManager.manifestUrl = manifestUrl.trim()
        }
        refreshConnectivity()
        viewModelScope.launch {
            if (!checkNetworkConnected()) {
                _uiState.update {
                    it.copy(
                        errorMessage = "Device is offline. Running cached OTA v${it.otaStatus.bundleVersion} seamlessly offline."
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(isOtaBusy = true, errorMessage = null, statusMessage = null) }
            when (val outcome = otaManager.checkAndApplyUpdate(force = false)) {
                is OtaCheckOutcome.Updated -> {
                    val newMarginMs = RelaySchema.DEFAULT_MARGIN_MS
                    val reaudited = withContext(Dispatchers.IO) {
                        repo.loadAuditedRelays(repo.ssUpstreamMap, newMarginMs / 1000.0)
                    }
                    _uiState.update {
                        it.copy(
                            isOtaBusy = false,
                            otaStatus = outcome.status,
                            relays = reaudited,
                            marginMs = newMarginMs,
                            sheetUrl = repo.sheetUrl,
                            statusMessage = "Updated OTA bundle to v${outcome.status.bundleVersion} (${outcome.status.sourceCommit}) and re-audited!"
                        )
                    }
                }
                is OtaCheckOutcome.AlreadyLatest -> {
                    _uiState.update {
                        it.copy(
                            isOtaBusy = false,
                            otaStatus = outcome.status,
                            statusMessage = "Already on latest OTA bundle (v${outcome.status.bundleVersion})."
                        )
                    }
                }
                is OtaCheckOutcome.Failed -> {
                    _uiState.update {
                        it.copy(
                            isOtaBusy = false,
                            otaStatus = outcome.status,
                            errorMessage = "OTA check failed: ${outcome.reason}"
                        )
                    }
                }
            }
        }
    }

    fun resetOtaToBundled() {
        viewModelScope.launch {
            _uiState.update { it.copy(isOtaBusy = true) }
            val resetStatus = otaManager.resetToBundled()
            val newMarginMs = RelaySchema.DEFAULT_MARGIN_MS
            val reaudited = withContext(Dispatchers.IO) {
                repo.loadAuditedRelays(repo.ssUpstreamMap, newMarginMs / 1000.0)
            }
            _uiState.update {
                it.copy(
                    isOtaBusy = false,
                    otaStatus = resetStatus,
                    relays = reaudited,
                    marginMs = newMarginMs,
                    statusMessage = "Restored bundled OTA v${resetStatus.bundleVersion}."
                )
            }
        }
    }

    suspend fun evaluateTccCurves(
        relays: List<RelayRecord>,
        baseVoltageKv: Double,
        faultType: FaultType,
        sampleCurrents: DoubleArray,
        showMpptcl: Boolean
    ): List<JsTccCurve>? {
        return otaManager.jsEvaluator.evaluateTccPlot(
            relays = relays,
            baseVoltageKv = baseVoltageKv,
            faultType = faultType,
            sampleCurrents = sampleCurrents,
            showMpptcl = showMpptcl,
            config = OtaConfigHolder.current
        )
    }

    fun updateSubstationUpstream(substationName: String, upstreamChoice: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val newMap = _uiState.value.ssUpstreamMap.toMutableMap().apply {
                put(substationName, upstreamChoice)
            }
            repo.ssUpstreamMap = newMap
            val updated = repo.loadAuditedRelays(newMap, _uiState.value.marginMs / 1000.0)
            _uiState.update {
                it.copy(
                    ssUpstreamMap = newMap,
                    relays = updated,
                    statusMessage = "Updated upstream source for $substationName & re-audited."
                )
            }
        }
    }

    fun updateMarginMs(marginMs: Int) {
        val clamped = marginMs.coerceIn(50, 500)
        viewModelScope.launch(Dispatchers.IO) {
            val updated = repo.loadAuditedRelays(_uiState.value.ssUpstreamMap, clamped / 1000.0)
            _uiState.update {
                it.copy(
                    marginMs = clamped,
                    relays = updated,
                    statusMessage = "Audit updated with ${clamped}ms coordination margin."
                )
            }
        }
    }

    fun saveRelay(
        record: RelayRecord,
        entryDirection: EntryDirection = EntryDirection.DOWNSTREAM,
        refRelayName: String = "Root / Source"
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _uiState.value
            val marginSec = state.marginMs / 1000.0
            val cleanFeeder = record.feeder.trim()
            val cleanSubstation = record.substation.trim().uppercase()
            val cleanDivision = record.division.trim().ifEmpty { "General" }

            val parentToSave = if (record.id > 0L) {
                record.parentRelay.trim().ifEmpty { "Root / Source" }
            } else {
                when (entryDirection) {
                    EntryDirection.DOWNSTREAM -> refRelayName.ifBlank { "Root / Source" }
                    EntryDirection.UPSTREAM, EntryDirection.NEW_ROOT -> "Root / Source"
                }
            }

            val reparentTarget = if (
                record.id == 0L &&
                entryDirection == EntryDirection.UPSTREAM &&
                refRelayName.isNotBlank() &&
                refRelayName != "Root / Source"
            ) refRelayName else null

            val updated = repo.upsertRelay(
                record = record.copy(
                    division = cleanDivision,
                    substation = cleanSubstation,
                    feeder = cleanFeeder,
                    parentRelay = parentToSave
                ),
                ssUpstreamMap = state.ssUpstreamMap,
                marginSec = marginSec,
                reparentTargetFeeder = reparentTarget
            )

            val (nextRole, nextParent) = when (record.hierarchy) {
                "1. 33kV Incoming" -> "2b. 33kV PTR Protection" to cleanFeeder
                "2b. 33kV PTR Protection" -> "3. 11kV Main PTR" to cleanFeeder
                "3. 11kV Main PTR" -> "4. 11kV Feeder" to cleanFeeder
                "4. 11kV Feeder" -> "4. 11kV Feeder" to parentToSave
                else -> state.workflow.role to cleanFeeder
            }

            val verb = if (record.id > 0L) "Updated" else "Saved"
            _uiState.update {
                it.copy(
                    relays = updated,
                    workflow = WorkflowState(
                        division = cleanDivision,
                        substation = cleanSubstation,
                        role = nextRole,
                        parent = nextParent
                    ),
                    statusMessage = "$verb '$cleanFeeder' and linked to '$parentToSave'."
                )
            }
        }
    }

    fun deleteRelay(record: RelayRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _uiState.value
            val updated = repo.deleteRelay(record.id, state.ssUpstreamMap, state.marginMs / 1000.0)
            _uiState.update {
                it.copy(
                    relays = updated,
                    statusMessage = "Removed ${record.feeder} and re-audited."
                )
            }
        }
    }

    fun loadSampleData(replace: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _uiState.value
            val marginSec = state.marginMs / 1000.0
            val defaultLinkMap = if (replace) {
                mapOf("CHAND" to "BINJHAWADA | 33kV Chand Outgoing (33 kV)")
            } else {
                state.ssUpstreamMap
            }
            repo.ssUpstreamMap = defaultLinkMap
            val updated = if (replace) {
                repo.replaceAll(SampleData.sampleSubstations(), defaultLinkMap, marginSec)
            } else {
                repo.appendAll(SampleData.sampleSubstations(), defaultLinkMap, marginSec)
            }
            _uiState.update {
                it.copy(
                    relays = updated,
                    ssUpstreamMap = defaultLinkMap,
                    statusMessage = "Loaded sample 33/11kV substations offline (${updated.size} bays)."
                )
            }
        }
    }

    fun clearDatabase() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.clearAll()
            _uiState.update {
                it.copy(
                    relays = emptyList(),
                    ssUpstreamMap = emptyMap(),
                    workflow = WorkflowState(),
                    lastMargin = null,
                    marginOverlay = null,
                    statusMessage = "Local database cleared."
                )
            }
        }
    }

    fun clearAnalyticsHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.clearAnalytics()
            _uiState.update {
                it.copy(
                    analyticsHistory = emptyList(),
                    statusMessage = "Analytics history cleared."
                )
            }
        }
    }

    fun calculateMargin(upRelay: RelayRecord, downRelay: RelayRecord, marginMs: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val marginSec = marginMs / 1000.0
            val cfg = OtaConfigHolder.current
            val ocRes = otaManager.jsEvaluator.calculateHighSet(upRelay, downRelay, FaultType.OC, marginSec, cfg)
                ?: RelayEngine.calculateHighSetLimit(upRelay, downRelay, FaultType.OC, marginSec)
            val efRes = otaManager.jsEvaluator.calculateHighSet(upRelay, downRelay, FaultType.EF, marginSec, cfg)
                ?: RelayEngine.calculateHighSetLimit(upRelay, downRelay, FaultType.EF, marginSec)

            val sameV = upRelay.voltage == downRelay.voltage
            val efConstrainedByOc = cfg.capEfByOcHs &&
                ocRes.finalLimitA != null &&
                efRes.finalLimitA != null &&
                efRes.finalLimitA > ocRes.finalLimitA
            val practicalEf = if (efConstrainedByOc) ocRes.finalLimitA else efRes.finalLimitA

            val upLabel = if (upRelay.id == RelaySchema.MPPTCL_DEFAULT_RELAY.id) {
                RelaySchema.MPPTCL_DEFAULT_LABEL
            } else {
                upRelay.displayLabel
            }

            val ui = MarginComputationUi(
                upstreamLabel = upLabel,
                downstreamLabel = downRelay.displayLabel,
                marginMs = marginMs,
                transRatio = ocRes.transRatio,
                sameVoltage = sameV,
                ocResult = ocRes,
                efResult = efRes,
                practicalEfLimitA = practicalEf,
                efConstrainedByOc = efConstrainedByOc
            )

            val overlay = MarginOverlay(
                ocLimitA = ocRes.finalLimitA,
                efLimitA = practicalEf,
                downstreamVoltageKv = RelayParsers.parseVoltage(downRelay.voltage)
            )

            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val analytics = AnalyticsRecord(
                timestamp = ts,
                division = downRelay.division,
                upstreamRelay = upLabel,
                downstreamRelay = downRelay.displayLabel,
                ptrNgrOhms = upRelay.ptrNgrOhms,
                maxNgrEfCeilingA = efRes.physicalCeilingA?.let { RelayEngine.roundTo(it, 2) },
                ocMathLimitA = ocRes.mathLimitA?.let { RelayEngine.roundTo(it, 2) },
                ocCeilingLimitA = ocRes.ceilingLimitA?.let { RelayEngine.roundTo(it, 2) },
                ocRecommendedLimitA = ocRes.finalLimitA?.let { RelayEngine.roundTo(it, 2) },
                ocMessage = ocRes.message,
                efMathLimitA = efRes.mathLimitA?.let { RelayEngine.roundTo(it, 2) },
                efCeilingLimitA = efRes.ceilingLimitA?.let { RelayEngine.roundTo(it, 2) },
                efRecommendedLimitA = practicalEf?.let { RelayEngine.roundTo(it, 2) },
                efMessage = if (efConstrainedByOc) "Constrained further by practical OC limit." else efRes.message,
                marginMs = marginMs,
                downstreamVoltageKv = RelayParsers.parseVoltage(downRelay.voltage)
            )

            val history = repo.saveAnalytics(analytics)
            _uiState.update {
                it.copy(
                    lastMargin = ui,
                    marginOverlay = overlay,
                    analyticsHistory = history,
                    statusMessage = "Calculated & saved offline to analytics history."
                )
            }
        }
    }

    // --- OFFLINE CSV IMPORT ---
    fun importCsvFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = runCatching {
                val resolver = getApplication<Application>().contentResolver
                val text = resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                    it.readText()
                } ?: error("Could not open selected CSV file.")
                CsvCodec.parseRelayCsv(text, fallbackTabName = "Local CSV")
            }
            result.fold(
                onSuccess = { parsed ->
                    if (parsed.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                errorMessage = "No valid relay rows found in the selected CSV."
                            )
                        }
                    } else {
                        val divs = parsed.map { it.division }.filter { it.isNotBlank() }.distinct().sorted()
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                stagedSourceLabel = "Local CSV (${parsed.size} rows)",
                                stagedRelays = parsed,
                                stagedDivision = divs.firstOrNull() ?: "",
                                stagedSubstation = "ALL SUBSTATIONS",
                                statusMessage = "Parsed ${parsed.size} feeders. Select Division/Substation to commit."
                            )
                        }
                    }
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(isBusy = false, errorMessage = "CSV import failed: ${e.message}")
                    }
                }
            )
        }
    }

    fun updateSheetSettings(url: String, tab: String) {
        repo.sheetUrl = url
        repo.lastTab = tab
        _uiState.update { it.copy(sheetUrl = url, sheetTab = tab) }
    }

    fun fetchFromPublicSheet(url: String, tab: String) {
        updateSheetSettings(url, tab)
        refreshConnectivity()
        viewModelScope.launch {
            if (!checkNetworkConnected()) {
                _uiState.update {
                    it.copy(
                        errorMessage = "Device is offline. All saved data remains available offline, or import a local CSV."
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            SheetCsvClient.fetchTab(url, tab).fold(
                onSuccess = { parsed ->
                    if (parsed.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                errorMessage = "Tab '$tab' returned no populated relay rows."
                            )
                        }
                    } else {
                        val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
                        val label = "$stamp ($tab)"
                        repo.lastSyncLabel = label
                        val divs = parsed.map { it.division }.filter { it.isNotBlank() }.distinct().sorted()
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                lastSyncLabel = label,
                                stagedSourceLabel = "Sheet: $tab (${parsed.size} rows)",
                                stagedRelays = parsed,
                                stagedDivision = divs.firstOrNull() ?: "",
                                stagedSubstation = "ALL SUBSTATIONS",
                                statusMessage = "Fetched ${parsed.size} rows. Choose Division/Substation to load offline."
                            )
                        }
                    }
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = e.message ?: "Failed to fetch sheet tab."
                        )
                    }
                }
            )
        }
    }

    fun selectStagedDivision(division: String) {
        _uiState.update { it.copy(stagedDivision = division, stagedSubstation = "ALL SUBSTATIONS") }
    }

    fun selectStagedSubstation(substation: String) {
        _uiState.update { it.copy(stagedSubstation = substation) }
    }

    fun clearStagedImport() {
        _uiState.update {
            it.copy(
                stagedSourceLabel = null,
                stagedRelays = emptyList(),
                stagedDivision = "",
                stagedSubstation = "ALL SUBSTATIONS"
            )
        }
    }

    fun commitStagedImport(replace: Boolean) {
        val state = _uiState.value
        val filtered = state.stagedRelays.filter { row ->
            (state.stagedDivision.isBlank() || row.division == state.stagedDivision) &&
                (state.stagedSubstation == "ALL SUBSTATIONS" || row.substation == state.stagedSubstation)
        }
        if (filtered.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "No matching rows to import.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val marginSec = state.marginMs / 1000.0
            val updated = if (replace) {
                repo.replaceAll(filtered, state.ssUpstreamMap, marginSec)
            } else {
                repo.appendAll(filtered, state.ssUpstreamMap, marginSec)
            }
            val action = if (replace) "Loaded" else "Appended"
            _uiState.update {
                it.copy(
                    relays = updated,
                    stagedSourceLabel = null,
                    stagedRelays = emptyList(),
                    statusMessage = "$action & audited ${filtered.size} feeders locally."
                )
            }
        }
    }

    fun exportRelaysToUri(uri: Uri, divisionFilter: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val rows = _uiState.value.relays.let { list ->
                if (divisionFilter.isNullOrBlank()) list else list.filter { it.division == divisionFilter }
            }
            val result = runCatching {
                val csv = CsvCodec.exportRelaysToCsv(rows)
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: error("Cannot write to target file.")
            }
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(statusMessage = "Exported ${rows.size} relays to CSV.")
                    }
                },
                onFailure = { e ->
                    _uiState.update { it.copy(errorMessage = "Export failed: ${e.message}") }
                }
            )
        }
    }

    fun shareRelaysCsv(context: Context, divisionFilter: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val rows = _uiState.value.relays.let { list ->
                if (divisionFilter.isNullOrBlank()) list else list.filter { it.division == divisionFilter }
            }
            if (rows.isEmpty()) {
                _uiState.update { it.copy(errorMessage = "No relays to share.") }
                return@launch
            }
            runCatching {
                val csv = CsvCodec.exportRelaysToCsv(rows)
                val tabLabel = RelayParsers.sanitizeTabName(divisionFilter ?: "ALL_RELAYS")
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                val file = File(dir, "DISCOM_${tabLabel}.csv")
                file.writeText(csv, Charsets.UTF_8)
                val shareUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        putExtra(Intent.EXTRA_SUBJECT, "DISCOM Relay Coordination - $tabLabel")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Relay CSV"))
                }
            }.onFailure { e ->
                _uiState.update { it.copy(errorMessage = "Share failed: ${e.message}") }
            }
        }
    }

    fun shareAnalyticsCsv(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val history = _uiState.value.analyticsHistory
            if (history.isEmpty()) {
                _uiState.update { it.copy(errorMessage = "No analytics history to share yet.") }
                return@launch
            }
            runCatching {
                val csv = CsvCodec.exportAnalyticsToCsv(history)
                val stamp = SimpleDateFormat("dd-MMM-yyyy", Locale.US).format(Date())
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                val file = File(dir, "Analytics_$stamp.csv")
                file.writeText(csv, Charsets.UTF_8)
                val shareUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        putExtra(Intent.EXTRA_SUBJECT, "DISCOM Relay Margin Analytics - $stamp")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Analytics CSV"))
                }
            }.onFailure { e ->
                _uiState.update { it.copy(errorMessage = "Share failed: ${e.message}") }
            }
        }
    }
}
