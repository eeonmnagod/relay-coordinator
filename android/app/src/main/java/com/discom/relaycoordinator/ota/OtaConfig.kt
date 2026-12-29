package com.discom.relaycoordinator.ota

import com.discom.relaycoordinator.data.RelayRecord
import org.json.JSONArray
import org.json.JSONObject

data class OtaManifest(
    val schemaVersion: Int = 1,
    val bundleVersion: Int = 1,
    val updatedAt: String = "Bundled",
    val sourceCommit: String = "bundled",
    val configFile: String = "relay_config.json",
    val configSha256: String = "",
    val engineFile: String = "relay_engine.js",
    val engineSha256: String = ""
) {
    companion object {
        fun fromJson(json: String): OtaManifest {
            val o = JSONObject(json)
            return OtaManifest(
                schemaVersion = o.optInt("schemaVersion", 1),
                bundleVersion = o.optInt("bundleVersion", 1),
                updatedAt = o.optString("updatedAt", "Bundled"),
                sourceCommit = o.optString("sourceCommit", "bundled"),
                configFile = o.optString("configFile", "relay_config.json"),
                configSha256 = o.optString("configSha256", ""),
                engineFile = o.optString("engineFile", "relay_engine.js"),
                engineSha256 = o.optString("engineSha256", "")
            )
        }
    }
}

data class OtaRelayConfig(
    val schemaVersion: Int = 1,
    val gsheetUrl: String =
        "https://docs.google.com/spreadsheets/d/1jzdbWPRC-zKd7qeQ9d5_eimUjqwYd5LbtCtTxmuhmOQ/edit?usp=sharing",
    val defaultMarginSec: Double = 0.100,
    val maxFaultCurrentA: Double = 50000.0,
    val instDropTimeSec: Double = 0.03,
    val hsToleranceMultiplier: Double = 1.005,
    val efPickupRatio: Double = 0.20,
    val defaultPlotBaseVoltage: String = "33 kV",
    val defaultCurveExponent: Double = 0.02,
    val curveConstants: Map<String, Double> = mapOf(
        "1.3 Sec curve" to 0.0607,
        "3.0 Sec curve" to 0.14
    ),
    val curveExponents: Map<String, Double> = emptyMap(),
    val mpptclDefaultLabel: String =
        "MPPTCL Default (33kV Source | 400/1A | OC 300A, EF 80A | 1.3s | TMS 0.1000)",
    val mpptclSourceRef: String = "MPPTCL 33kV Source (400/1A)",
    val mpptclDefaultRelay: RelayRecord = defaultMpptclRelay(),
    val roleOptions: List<String> = listOf(
        "1. 33kV Incoming",
        "2a. 33kV Outgoing",
        "2b. 33kV PTR Protection",
        "3. 11kV Main PTR",
        "4. 11kV Feeder"
    ),
    val allHierarchyOptions: List<String> = listOf(
        "0. 132kV Source",
        "1. 33kV Incoming",
        "2a. 33kV Outgoing",
        "2b. 33kV PTR Protection",
        "3. 11kV Main PTR",
        "4. 11kV Feeder"
    ),
    val roleVoltageDefault: Map<String, String> = mapOf(
        "0. 132kV Source" to "132 kV",
        "1. 33kV Incoming" to "33 kV",
        "2a. 33kV Outgoing" to "33 kV",
        "2b. 33kV PTR Protection" to "33 kV",
        "3. 11kV Main PTR" to "11 kV",
        "4. 11kV Feeder" to "11 kV"
    ),
    val hvPtrKeywords: List<String> = listOf("ptr", "mva", "trafo", "transformer", "tx"),
    val hvOutgoingKeywords: List<String> = listOf("out", "outgoing", "tie"),
    val lvMainKeywords: List<String> = listOf("ptr", "main", "incomer", "inc", "mva", "lv", "trafo", "transformer"),
    val capEfByOcHs: Boolean = true,
    val ignore33kvPtrEf: Boolean = true,
    val isolateEfByVoltage: Boolean = true,
    val rawJson: String = "{}"
) {
    companion object {
        fun defaultMpptclRelay(): RelayRecord = RelayRecord(
            id = -1L,
            division = "MPPTCL",
            substation = "MPPTCL_132KV_SS",
            feeder = "33kV Source Incomer (MPPTCL)",
            voltage = "33 kV",
            ctA = 400.0,
            curve = "1.3 Sec curve",
            ptrMva = null,
            ptrZPct = null,
            ptrNgrOhms = null,
            maxNgrEfA = null,
            ocPickupA = 300.0,
            ocTms = 0.1000,
            ocInstA = null,
            efPickupA = 80.0,
            efTms = 0.1000,
            efInstA = null,
            hierarchy = "0. 132kV Source",
            parentRelay = "Root / Source",
            upstreamRef = "MPPTCL Grid Source",
            ocHsCheck100ms = "SOURCE",
            ocTmsCheck = "PASS",
            efHsCheck100ms = "SOURCE",
            efTmsCheck = "PASS",
            auditNote = "MPPTCL reference source relay (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000)."
        )

        private fun JSONArray?.toStringList(fallback: List<String>): List<String> {
            if (this == null || length() == 0) return fallback
            return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
                .ifEmpty { fallback }
        }

        private fun JSONObject?.optDoubleOrNull(key: String): Double? {
            if (this == null || !has(key) || isNull(key)) return null
            val v = optDouble(key, Double.NaN)
            return if (v.isNaN()) null else v
        }

        fun fromJson(json: String): OtaRelayConfig {
            val o = JSONObject(json)
            val defaults = OtaRelayConfig()

            val ccObj = o.optJSONObject("curveConstants")
            val curveConstants = if (ccObj != null && ccObj.length() > 0) {
                buildMap {
                    val keys = ccObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = ccObj.optDouble(k, Double.NaN)
                        if (!v.isNaN()) put(k, v)
                    }
                }.ifEmpty { defaults.curveConstants }
            } else defaults.curveConstants

            val ceObj = o.optJSONObject("curveExponents")
            val curveExponents = if (ceObj != null) {
                buildMap {
                    val keys = ceObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = ceObj.optDouble(k, Double.NaN)
                        if (!v.isNaN()) put(k, v)
                    }
                }
            } else emptyMap()

            val mObj = o.optJSONObject("mpptclDefaultRelay")
            val mpptclRelay = if (mObj != null) {
                val base = defaults.mpptclDefaultRelay
                base.copy(
                    division = mObj.optString("division", base.division),
                    substation = mObj.optString("substation", base.substation),
                    feeder = mObj.optString("feeder", base.feeder),
                    voltage = mObj.optString("voltage", base.voltage),
                    ctA = mObj.optDoubleOrNull("ctA") ?: base.ctA,
                    curve = mObj.optString("curve", base.curve),
                    ocPickupA = mObj.optDoubleOrNull("ocPickupA") ?: base.ocPickupA,
                    ocTms = mObj.optDoubleOrNull("ocTms") ?: base.ocTms,
                    ocInstA = mObj.optDoubleOrNull("ocInstA"),
                    efPickupA = mObj.optDoubleOrNull("efPickupA") ?: base.efPickupA,
                    efTms = mObj.optDoubleOrNull("efTms") ?: base.efTms,
                    efInstA = mObj.optDoubleOrNull("efInstA"),
                    hierarchy = mObj.optString("hierarchy", base.hierarchy),
                    parentRelay = mObj.optString("parentRelay", base.parentRelay),
                    auditNote = mObj.optString("auditNote", base.auditNote)
                )
            } else defaults.mpptclDefaultRelay

            val roleOptions = o.optJSONArray("roleOptions").toStringList(defaults.roleOptions)
            val allHierarchy = o.optJSONArray("allHierarchyOptions").toStringList(
                listOf("0. 132kV Source") + roleOptions
            )

            val rvdObj = o.optJSONObject("roleVoltageDefault")
            val roleVoltageDefault = if (rvdObj != null && rvdObj.length() > 0) {
                buildMap {
                    val keys = rvdObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        put(k, rvdObj.optString(k, "11 kV"))
                    }
                }
            } else defaults.roleVoltageDefault

            val kwObj = o.optJSONObject("hierarchyKeywords")
            val auditRules = o.optJSONObject("auditRules")

            return OtaRelayConfig(
                schemaVersion = o.optInt("schemaVersion", 1),
                gsheetUrl = o.optString("gsheetUrl", defaults.gsheetUrl),
                defaultMarginSec = o.optDouble("defaultMarginSec", defaults.defaultMarginSec),
                maxFaultCurrentA = o.optDouble("maxFaultCurrentA", defaults.maxFaultCurrentA),
                instDropTimeSec = o.optDouble("instDropTimeSec", defaults.instDropTimeSec),
                hsToleranceMultiplier = o.optDouble("hsToleranceMultiplier", defaults.hsToleranceMultiplier),
                efPickupRatio = o.optDouble("efPickupRatio", defaults.efPickupRatio),
                defaultPlotBaseVoltage = o.optString("defaultPlotBaseVoltage", defaults.defaultPlotBaseVoltage),
                defaultCurveExponent = o.optDouble("defaultCurveExponent", defaults.defaultCurveExponent),
                curveConstants = curveConstants,
                curveExponents = curveExponents,
                mpptclDefaultLabel = o.optString("mpptclDefaultLabel", defaults.mpptclDefaultLabel),
                mpptclSourceRef = o.optString("mpptclSourceRef", defaults.mpptclSourceRef),
                mpptclDefaultRelay = mpptclRelay,
                roleOptions = roleOptions,
                allHierarchyOptions = allHierarchy,
                roleVoltageDefault = roleVoltageDefault,
                hvPtrKeywords = kwObj?.optJSONArray("hvPtr").toStringList(defaults.hvPtrKeywords),
                hvOutgoingKeywords = kwObj?.optJSONArray("hvOutgoing").toStringList(defaults.hvOutgoingKeywords),
                lvMainKeywords = kwObj?.optJSONArray("lvMain").toStringList(defaults.lvMainKeywords),
                capEfByOcHs = auditRules?.optBoolean("capEfByOcHs", true) ?: true,
                ignore33kvPtrEf = auditRules?.optBoolean("ignore33kvPtrEf", true) ?: true,
                isolateEfByVoltage = auditRules?.optBoolean("isolateEfByVoltage", true) ?: true,
                rawJson = json
            )
        }
    }
}

data class OtaStatus(
    val bundleVersion: Int = 1,
    val source: String = "Bundled",
    val sourceCommit: String = "bundled",
    val updatedAt: String = "Bundled",
    val engineActive: Boolean = false,
    val lastCheckedLabel: String = "Not checked yet",
    val manifestUrl: String = DEFAULT_MANIFEST_URL
) {
    companion object {
        const val DEFAULT_MANIFEST_URL =
            "https://raw.githubusercontent.com/eeonmnagod/relay-coordinator/main/ota/manifest.json"
    }
}

/**
 * Thread-safe singleton holding the currently active OTA config so domain helpers,
 * UI defaults, and CSV/Sheet links automatically pick up OTA updates without app restarts.
 */
object OtaConfigHolder {
    @Volatile
    var current: OtaRelayConfig = OtaRelayConfig()
}
