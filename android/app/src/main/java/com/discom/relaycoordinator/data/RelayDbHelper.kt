package com.discom.relaycoordinator.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class RelayDbHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_RELAYS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                division TEXT NOT NULL,
                substation TEXT NOT NULL,
                feeder TEXT NOT NULL,
                voltage TEXT NOT NULL,
                ct_a REAL,
                curve TEXT NOT NULL,
                ptr_mva REAL,
                ptr_z_pct REAL,
                ptr_ngr_ohms REAL,
                max_ngr_ef_a REAL,
                oc_pickup_a REAL,
                oc_tms REAL,
                oc_inst_a REAL,
                ef_pickup_a REAL,
                ef_tms REAL,
                ef_inst_a REAL,
                hierarchy TEXT NOT NULL,
                parent_relay TEXT NOT NULL DEFAULT '',
                upstream_ref TEXT NOT NULL,
                hs_check_100ms TEXT NOT NULL,
                rec_hs_limit_a REAL,
                tms_check TEXT NOT NULL,
                ef_hs_check_100ms TEXT NOT NULL DEFAULT 'N/A',
                rec_ef_hs_limit_a REAL,
                ef_tms_check TEXT NOT NULL DEFAULT 'PASS',
                audit_note TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_ANALYTICS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp TEXT NOT NULL,
                division TEXT NOT NULL,
                upstream_relay TEXT NOT NULL,
                downstream_relay TEXT NOT NULL,
                ptr_ngr_ohms REAL,
                max_ngr_ef_ceiling_a REAL,
                oc_math_limit_a REAL,
                oc_ceiling_limit_a REAL,
                oc_recommended_limit_a REAL,
                oc_message TEXT NOT NULL,
                ef_math_limit_a REAL,
                ef_ceiling_limit_a REAL,
                ef_recommended_limit_a REAL,
                ef_message TEXT NOT NULL,
                margin_ms INTEGER NOT NULL,
                downstream_voltage_kv REAL NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_RELAYS ADD COLUMN parent_relay TEXT NOT NULL DEFAULT ''")
            }
        }
        if (oldVersion < 3) {
            // Preserve all existing offline relay & analytics records on upgrade
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_RELAYS ADD COLUMN ef_hs_check_100ms TEXT NOT NULL DEFAULT 'N/A'")
            }
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_RELAYS ADD COLUMN rec_ef_hs_limit_a REAL")
            }
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_RELAYS ADD COLUMN ef_tms_check TEXT NOT NULL DEFAULT 'PASS'")
            }
        }
    }

    fun getAllRelays(): List<RelayRecord> {
        val db = readableDatabase
        val list = mutableListOf<RelayRecord>()
        db.rawQuery("SELECT * FROM $TABLE_RELAYS ORDER BY substation, id", null).use { c ->
            while (c.moveToNext()) {
                list.add(c.toRelayRecord())
            }
        }
        return list
    }

    fun replaceAllRelays(records: List<RelayRecord>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_RELAYS, null, null)
            for (r in records) {
                db.insert(TABLE_RELAYS, null, r.toContentValues())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertAnalytics(record: AnalyticsRecord): Long {
        return writableDatabase.insert(TABLE_ANALYTICS, null, record.toContentValues())
    }

    fun getAllAnalytics(): List<AnalyticsRecord> {
        val db = readableDatabase
        val list = mutableListOf<AnalyticsRecord>()
        db.rawQuery("SELECT * FROM $TABLE_ANALYTICS ORDER BY id DESC LIMIT 100", null).use { c ->
            while (c.moveToNext()) {
                list.add(c.toAnalyticsRecord())
            }
        }
        return list
    }

    fun clearAnalytics() {
        writableDatabase.delete(TABLE_ANALYTICS, null, null)
    }

    private fun ContentValues.putNullableDouble(key: String, value: Double?) {
        if (value == null || value.isNaN()) putNull(key) else put(key, value)
    }

    private fun Cursor.getNullableDouble(columnName: String): Double? {
        val idx = getColumnIndex(columnName)
        return if (idx < 0 || isNull(idx)) null else getDouble(idx)
    }

    private fun Cursor.getStringOrDefault(columnName: String, defaultVal: String = ""): String {
        val idx = getColumnIndex(columnName)
        return if (idx < 0 || isNull(idx)) defaultVal else getString(idx)
    }

    private fun RelayRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("division", division)
        put("substation", substation)
        put("feeder", feeder)
        put("voltage", voltage)
        putNullableDouble("ct_a", ctA)
        put("curve", curve)
        putNullableDouble("ptr_mva", ptrMva)
        putNullableDouble("ptr_z_pct", ptrZPct)
        putNullableDouble("ptr_ngr_ohms", ptrNgrOhms)
        putNullableDouble("max_ngr_ef_a", maxNgrEfA)
        putNullableDouble("oc_pickup_a", ocPickupA)
        putNullableDouble("oc_tms", ocTms)
        putNullableDouble("oc_inst_a", ocInstA)
        putNullableDouble("ef_pickup_a", efPickupA)
        putNullableDouble("ef_tms", efTms)
        putNullableDouble("ef_inst_a", efInstA)
        put("hierarchy", hierarchy)
        put("parent_relay", parentRelay)
        put("upstream_ref", upstreamRef)
        // Reuse existing column names for OC checks so upgrades preserve data seamlessly
        put("hs_check_100ms", ocHsCheck100ms)
        putNullableDouble("rec_hs_limit_a", recOcHsLimitA)
        put("tms_check", ocTmsCheck)
        put("ef_hs_check_100ms", efHsCheck100ms)
        putNullableDouble("rec_ef_hs_limit_a", recEfHsLimitA)
        put("ef_tms_check", efTmsCheck)
        put("audit_note", auditNote)
    }

    private fun Cursor.toRelayRecord(): RelayRecord = RelayRecord(
        id = getLong(getColumnIndexOrThrow("id")),
        division = getString(getColumnIndexOrThrow("division")),
        substation = getString(getColumnIndexOrThrow("substation")),
        feeder = getString(getColumnIndexOrThrow("feeder")),
        voltage = getString(getColumnIndexOrThrow("voltage")),
        ctA = getNullableDouble("ct_a"),
        curve = getString(getColumnIndexOrThrow("curve")),
        ptrMva = getNullableDouble("ptr_mva"),
        ptrZPct = getNullableDouble("ptr_z_pct"),
        ptrNgrOhms = getNullableDouble("ptr_ngr_ohms"),
        maxNgrEfA = getNullableDouble("max_ngr_ef_a"),
        ocPickupA = getNullableDouble("oc_pickup_a"),
        ocTms = getNullableDouble("oc_tms"),
        ocInstA = getNullableDouble("oc_inst_a"),
        efPickupA = getNullableDouble("ef_pickup_a"),
        efTms = getNullableDouble("ef_tms"),
        efInstA = getNullableDouble("ef_inst_a"),
        hierarchy = getString(getColumnIndexOrThrow("hierarchy")),
        parentRelay = getStringOrDefault("parent_relay", ""),
        upstreamRef = getString(getColumnIndexOrThrow("upstream_ref")),
        ocHsCheck100ms = getStringOrDefault("hs_check_100ms", "N/A"),
        recOcHsLimitA = getNullableDouble("rec_hs_limit_a"),
        ocTmsCheck = getStringOrDefault("tms_check", "PASS"),
        efHsCheck100ms = getStringOrDefault("ef_hs_check_100ms", "N/A"),
        recEfHsLimitA = getNullableDouble("rec_ef_hs_limit_a"),
        efTmsCheck = getStringOrDefault("ef_tms_check", "PASS"),
        auditNote = getString(getColumnIndexOrThrow("audit_note"))
    )

    private fun AnalyticsRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("timestamp", timestamp)
        put("division", division)
        put("upstream_relay", upstreamRelay)
        put("downstream_relay", downstreamRelay)
        putNullableDouble("ptr_ngr_ohms", ptrNgrOhms)
        putNullableDouble("max_ngr_ef_ceiling_a", maxNgrEfCeilingA)
        putNullableDouble("oc_math_limit_a", ocMathLimitA)
        putNullableDouble("oc_ceiling_limit_a", ocCeilingLimitA)
        putNullableDouble("oc_recommended_limit_a", ocRecommendedLimitA)
        put("oc_message", ocMessage)
        putNullableDouble("ef_math_limit_a", efMathLimitA)
        putNullableDouble("ef_ceiling_limit_a", efCeilingLimitA)
        putNullableDouble("ef_recommended_limit_a", efRecommendedLimitA)
        put("ef_message", efMessage)
        put("margin_ms", marginMs)
        put("downstream_voltage_kv", downstreamVoltageKv)
    }

    private fun Cursor.toAnalyticsRecord(): AnalyticsRecord = AnalyticsRecord(
        id = getLong(getColumnIndexOrThrow("id")),
        timestamp = getString(getColumnIndexOrThrow("timestamp")),
        division = getString(getColumnIndexOrThrow("division")),
        upstreamRelay = getString(getColumnIndexOrThrow("upstream_relay")),
        downstreamRelay = getString(getColumnIndexOrThrow("downstream_relay")),
        ptrNgrOhms = getNullableDouble("ptr_ngr_ohms"),
        maxNgrEfCeilingA = getNullableDouble("max_ngr_ef_ceiling_a"),
        ocMathLimitA = getNullableDouble("oc_math_limit_a"),
        ocCeilingLimitA = getNullableDouble("oc_ceiling_limit_a"),
        ocRecommendedLimitA = getNullableDouble("oc_recommended_limit_a"),
        ocMessage = getString(getColumnIndexOrThrow("oc_message")),
        efMathLimitA = getNullableDouble("ef_math_limit_a"),
        efCeilingLimitA = getNullableDouble("ef_ceiling_limit_a"),
        efRecommendedLimitA = getNullableDouble("ef_recommended_limit_a"),
        efMessage = getString(getColumnIndexOrThrow("ef_message")),
        marginMs = getInt(getColumnIndexOrThrow("margin_ms")),
        downstreamVoltageKv = getDouble(getColumnIndexOrThrow("downstream_voltage_kv"))
    )

    companion object {
        private const val DB_NAME = "discom_relay_offline.db"
        private const val DB_VERSION = 3
        private const val TABLE_RELAYS = "relays"
        private const val TABLE_ANALYTICS = "analytics_history"
    }
}
