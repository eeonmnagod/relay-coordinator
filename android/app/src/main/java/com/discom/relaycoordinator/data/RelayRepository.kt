package com.discom.relaycoordinator.data

import android.content.Context
import com.discom.relaycoordinator.domain.RelayEngine
import com.discom.relaycoordinator.ota.OtaConfigHolder
import com.discom.relaycoordinator.ota.OtaJsEvaluator
import org.json.JSONObject

/**
 * Offline-first repository backed by SQLite + SharedPreferences metadata.
 * Executes audits via the OTA-updatable JS engine inside [OtaJsEvaluator] when available
 * (falling back cleanly to Kotlin [RelayEngine] whenever needed).
 */
class RelayRepository(
    context: Context,
    private val jsEvaluator: OtaJsEvaluator? = null
) {

    private val dbHelper = RelayDbHelper(context.applicationContext)
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private suspend fun executeAudit(
        records: List<RelayRecord>,
        ssUpstreamMap: Map<String, String>,
        marginSec: Double
    ): List<RelayRecord> {
        if (records.isEmpty()) return emptyList()
        val jsResult = jsEvaluator?.runAudit(
            records = records,
            ssUpstreamMap = ssUpstreamMap,
            marginSec = marginSec,
            config = OtaConfigHolder.current
        )
        return jsResult ?: RelayEngine.runHierarchicalAudit(records, ssUpstreamMap, marginSec)
    }

    suspend fun loadAuditedRelays(
        ssUpstreamMap: Map<String, String> = this.ssUpstreamMap,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec
    ): List<RelayRecord> {
        val raw = dbHelper.getAllRelays()
        if (raw.isEmpty()) return emptyList()
        val audited = executeAudit(raw, ssUpstreamMap, marginSec)
        dbHelper.replaceAllRelays(audited)
        return dbHelper.getAllRelays()
    }

    suspend fun upsertRelay(
        record: RelayRecord,
        ssUpstreamMap: Map<String, String> = this.ssUpstreamMap,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec,
        reparentTargetFeeder: String? = null
    ): List<RelayRecord> {
        val current = dbHelper.getAllRelays().toMutableList()
        val cleanSs = record.substation.trim().uppercase()
        val cleanFeeder = record.feeder.trim()
        val prepared = RelayEngine.withComputedPtrDerived(
            record.copy(
                division = record.division.trim().ifEmpty { "General" },
                substation = cleanSs,
                feeder = cleanFeeder,
                parentRelay = record.parentRelay.trim(),
                ocTms = record.ocTms?.let { RelayEngine.roundTo(it, 4) },
                efTms = record.efTms?.let { RelayEngine.roundTo(it, 4) }
            )
        )

        if (prepared.id > 0L) {
            val idx = current.indexOfFirst { it.id == prepared.id }
            if (idx >= 0) current[idx] = prepared else current.add(prepared)
        } else {
            current.add(prepared)
        }

        if (!reparentTargetFeeder.isNullOrBlank() && reparentTargetFeeder != "Root / Source") {
            for (i in current.indices) {
                val r = current[i]
                if (r.substation.uppercase() == cleanSs &&
                    r.feeder.trim() == reparentTargetFeeder.trim() &&
                    !(r.id == prepared.id && prepared.id > 0L)
                ) {
                    current[i] = r.copy(parentRelay = cleanFeeder)
                }
            }
        }

        val audited = executeAudit(current, ssUpstreamMap, marginSec)
        dbHelper.replaceAllRelays(audited)
        return dbHelper.getAllRelays()
    }

    suspend fun deleteRelay(
        id: Long,
        ssUpstreamMap: Map<String, String> = this.ssUpstreamMap,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec
    ): List<RelayRecord> {
        val remaining = dbHelper.getAllRelays().filterNot { it.id == id }
        val audited = executeAudit(remaining, ssUpstreamMap, marginSec)
        dbHelper.replaceAllRelays(audited)
        return dbHelper.getAllRelays()
    }

    suspend fun replaceAll(
        records: List<RelayRecord>,
        ssUpstreamMap: Map<String, String> = this.ssUpstreamMap,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec
    ): List<RelayRecord> {
        val prepared = records.map { RelayEngine.withComputedPtrDerived(it) }
        val audited = executeAudit(prepared, ssUpstreamMap, marginSec)
        dbHelper.replaceAllRelays(audited)
        return dbHelper.getAllRelays()
    }

    suspend fun appendAll(
        newRecords: List<RelayRecord>,
        ssUpstreamMap: Map<String, String> = this.ssUpstreamMap,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec
    ): List<RelayRecord> {
        val existing = dbHelper.getAllRelays()
        val preparedNew = newRecords.map { RelayEngine.withComputedPtrDerived(it.copy(id = 0L)) }
        val audited = executeAudit(existing + preparedNew, ssUpstreamMap, marginSec)
        dbHelper.replaceAllRelays(audited)
        return dbHelper.getAllRelays()
    }

    fun clearAll() {
        dbHelper.replaceAllRelays(emptyList())
        ssUpstreamMap = emptyMap()
    }

    fun loadAnalyticsHistory(): List<AnalyticsRecord> = dbHelper.getAllAnalytics()

    fun saveAnalytics(record: AnalyticsRecord): List<AnalyticsRecord> {
        dbHelper.insertAnalytics(record)
        return dbHelper.getAllAnalytics()
    }

    fun clearAnalytics() = dbHelper.clearAnalytics()

    var ssUpstreamMap: Map<String, String>
        get() {
            val raw = prefs.getString(KEY_SS_UPSTREAM_MAP, null) ?: return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val map = mutableMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = obj.optString(k, RelaySchema.MPPTCL_DEFAULT_LABEL)
                }
                map
            }.getOrDefault(emptyMap())
        }
        set(value) {
            val obj = JSONObject()
            value.forEach { (k, v) -> obj.put(k, v) }
            prefs.edit().putString(KEY_SS_UPSTREAM_MAP, obj.toString()).apply()
        }

    var sheetUrl: String
        get() = prefs.getString(KEY_SHEET_URL, null)?.takeIf { it.isNotBlank() }
            ?: RelaySchema.DEFAULT_GSHEET_URL
        set(value) = prefs.edit().putString(KEY_SHEET_URL, value).apply()

    var lastTab: String
        get() = prefs.getString(KEY_LAST_TAB, "Form Responses 1") ?: "Form Responses 1"
        set(value) = prefs.edit().putString(KEY_LAST_TAB, value).apply()

    var lastSyncLabel: String
        get() = prefs.getString(KEY_LAST_SYNC, "Never (Offline only)") ?: "Never (Offline only)"
        set(value) = prefs.edit().putString(KEY_LAST_SYNC, value).apply()

    companion object {
        private const val PREFS_NAME = "relay_prefs"
        private const val KEY_SHEET_URL = "sheet_url"
        private const val KEY_LAST_TAB = "last_tab"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_SS_UPSTREAM_MAP = "ss_upstream_map"
    }
}
