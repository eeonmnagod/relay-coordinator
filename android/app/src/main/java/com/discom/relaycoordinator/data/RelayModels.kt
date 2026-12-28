package com.discom.relaycoordinator.data

import com.discom.relaycoordinator.ota.OtaConfigHolder
import com.discom.relaycoordinator.ota.OtaRelayConfig

/**
 * Mirrors BASE_COLUMNS + AUDIT_COLUMNS from latest relay_app.py (dual OC & EF audits + Parent Relay),
 * with a local SQLite row ID for offline CRUD.
 */
data class RelayRecord(
    val id: Long = 0L,
    val division: String = "Chaurai",
    val substation: String = "",
    val feeder: String = "",
    val voltage: String = "11 kV",
    val ctA: Double? = null,
    val curve: String = "1.3 Sec curve",
    val ptrMva: Double? = null,
    val ptrZPct: Double? = null,
    val ptrNgrOhms: Double? = null,
    val maxNgrEfA: Double? = null,
    val ocPickupA: Double? = null,
    val ocTms: Double? = null,
    val ocInstA: Double? = null,
    val efPickupA: Double? = null,
    val efTms: Double? = null,
    val efInstA: Double? = null,
    // Hierarchy & dual OC/EF audit output fields
    val hierarchy: String = "",
    val parentRelay: String = "",
    val upstreamRef: String = "Root / Source",
    val ocHsCheck100ms: String = "N/A",
    val recOcHsLimitA: Double? = null,
    val ocTmsCheck: String = "PASS",
    val efHsCheck100ms: String = "N/A",
    val recEfHsLimitA: Double? = null,
    val efTmsCheck: String = "PASS",
    val auditNote: String = ""
) {
    private val allChecks: List<String>
        get() = listOf(ocHsCheck100ms, ocTmsCheck, efHsCheck100ms, efTmsCheck)

    val isFailed: Boolean
        get() = allChecks.any { it.contains("FAIL", ignoreCase = true) }

    val isSource: Boolean
        get() = ocHsCheck100ms.equals("SOURCE", ignoreCase = true)

    val isFullPass: Boolean
        get() = allChecks.all {
            it.contains("PASS", ignoreCase = true) || it.startsWith("N/A", ignoreCase = true)
        } && (ocHsCheck100ms.contains("PASS", ignoreCase = true) || ocTmsCheck.contains("PASS", ignoreCase = true))

    val displayLabel: String
        get() = "$substation - $feeder ($voltage)"

    val crossSubstationKey: String
        get() = "$substation | $feeder ($voltage)"
}

data class ElementAuditResult(
    val recHsLimitA: Double?,
    val hsStatus: String,
    val tmsStatus: String,
    val note: String
)

data class PtrStats(
    val vLnVolts: Double,
    val iFlAmps: Double?,
    val max3phScA: Double?,
    val maxEfCurrentA: Double?,
    val recEfPickupA: Double?,
    val plugSettingPct: Double
)

data class HighSetResult(
    val finalLimitA: Double?,
    val mathLimitA: Double?,
    val ceilingLimitA: Double?,
    val physicalCeilingA: Double?,
    val transRatio: Double,
    val message: String
)

data class AnalyticsRecord(
    val id: Long = 0L,
    val timestamp: String,
    val division: String,
    val upstreamRelay: String,
    val downstreamRelay: String,
    val ptrNgrOhms: Double?,
    val maxNgrEfCeilingA: Double?,
    val ocMathLimitA: Double?,
    val ocCeilingLimitA: Double?,
    val ocRecommendedLimitA: Double?,
    val ocMessage: String,
    val efMathLimitA: Double?,
    val efCeilingLimitA: Double?,
    val efRecommendedLimitA: Double?,
    val efMessage: String,
    val marginMs: Int = 100,
    val downstreamVoltageKv: Double = 11.0
)

data class MarginOverlay(
    val ocLimitA: Double?,
    val efLimitA: Double?,
    val downstreamVoltageKv: Double
)

enum class FaultType(val key: String, val label: String) {
    OC("OC", "Phase Overcurrent (OC)"),
    EF("EF", "Earth Fault (EF)")
}

enum class EntryDirection(val label: String) {
    DOWNSTREAM("Downstream (Child of selected relay)"),
    UPSTREAM("Upstream (New parent above selected relay)"),
    NEW_ROOT("New Root / Start of Substation")
}

object RelaySchema {
    const val MPPTCL_SUBSTATION = "MPPTCL_132KV_SS"

    val DEFAULT_GSHEET_URL: String
        get() = OtaConfigHolder.current.gsheetUrl

    val MPPTCL_DEFAULT_LABEL: String
        get() = OtaConfigHolder.current.mpptclDefaultLabel

    val MPPTCL_SOURCE_REF: String
        get() = OtaConfigHolder.current.mpptclSourceRef

    val MPPTCL_DEFAULT_RELAY: RelayRecord
        get() = OtaConfigHolder.current.mpptclDefaultRelay

    val ROLE_OPTIONS: List<String>
        get() = OtaConfigHolder.current.roleOptions

    val ALL_HIERARCHY_OPTIONS: List<String>
        get() = OtaConfigHolder.current.allHierarchyOptions

    val ROLE_VOLTAGE_DEFAULT: Map<String, String>
        get() = OtaConfigHolder.current.roleVoltageDefault

    val DEFAULT_PLOT_BASE_VOLTAGE: String
        get() = OtaConfigHolder.current.defaultPlotBaseVoltage

    val DEFAULT_MARGIN_MS: Int
        get() = (OtaConfigHolder.current.defaultMarginSec * 1000.0).toInt()

    fun configSnapshot(): OtaRelayConfig = OtaConfigHolder.current

    val BASE_COLUMNS = listOf(
        "Division", "Substation", "Feeder", "Voltage", "CT (A)", "Curve",
        "PTR MVA", "PTR %Z", "PTR NGR (Ohms)", "Max NGR EF (A)",
        "OC Pick-up (A)", "OC TMS", "OC Inst (A)",
        "EF Pick-up (A)", "EF TMS", "EF Inst (A)"
    )

    val AUDIT_COLUMNS = listOf(
        "Hierarchy", "Parent Relay", "Upstream Ref",
        "100ms OC HS Check", "Rec. OC HS <= (A)", "OC TMS Check",
        "100ms EF HS Check", "Rec. EF HS <= (A)", "EF TMS Check",
        "Audit Note"
    )

    val COLUMNS = BASE_COLUMNS + AUDIT_COLUMNS

    val VOLTAGE_OPTIONS = listOf("132 kV", "33 kV", "11 kV")
    val PLOT_BASE_VOLTAGES = listOf("11 kV", "33 kV", "132 kV")
}
