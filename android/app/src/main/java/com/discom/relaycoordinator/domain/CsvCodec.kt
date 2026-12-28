package com.discom.relaycoordinator.domain

import com.discom.relaycoordinator.data.AnalyticsRecord
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import java.util.Locale

/**
 * Pure Kotlin RFC-4180 CSV encoder/decoder + intelligent importer supporting BOTH:
 *  1. Saved DISCOM CSV format (dual OC/EF audit columns + Hierarchy & Parent Relay)
 *  2. Raw Google Form / 'Form Responses 1' export format using keyword coalescing
 */
object CsvCodec {

    fun parseCsvRows(rawCsv: String): List<List<String>> {
        val text = rawCsv.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.clear()
                    }
                    '\r' -> {
                        currentRow.add(field.toString())
                        field.clear()
                        if (currentRow.any { it.isNotBlank() }) rows.add(currentRow.toList())
                        currentRow.clear()
                        if (i + 1 < text.length && text[i + 1] == '\n') i++
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.clear()
                        if (currentRow.any { it.isNotBlank() }) rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            if (currentRow.any { it.isNotBlank() }) rows.add(currentRow.toList())
        }
        return rows
    }

    fun parseRelayCsv(rawCsv: String, fallbackTabName: String = "Imported"): List<RelayRecord> {
        val allValues = parseCsvRows(rawCsv)
        if (allValues.size < 2) return emptyList()

        val headers = allValues[0].map { it.trim() }
        val rows = allValues.drop(1)

        // Format 1: Already normalized saved CSV format
        if (headers.contains("OC Pick-up (A)") && headers.contains("Substation")) {
            val headerIndex = headers.withIndex().associate { (idx, h) -> h to idx }
            fun cell(r: List<String>, col: String): String {
                val idx = headerIndex[col] ?: return ""
                return r.getOrNull(idx)?.trim() ?: ""
            }
            val parsed = rows.mapNotNull { r ->
                val feeder = cell(r, "Feeder")
                val substation = cell(r, "Substation").uppercase(Locale.ROOT)
                if (feeder.isEmpty() && substation.isEmpty()) return@mapNotNull null

                val voltage = RelayParsers.normalizeVoltageLabel(cell(r, "Voltage").ifEmpty { "11 kV" })
                val rec = RelayRecord(
                    division = cell(r, "Division").ifEmpty { fallbackTabName },
                    substation = substation.ifEmpty { "UNSPECIFIED" },
                    feeder = feeder.ifEmpty { "Feeder" },
                    voltage = voltage,
                    ctA = RelayParsers.cleanNumericField(cell(r, "CT (A)")),
                    curve = RelayParsers.normalizeCurveLabel(cell(r, "Curve")),
                    ptrMva = RelayParsers.cleanNumericField(cell(r, "PTR MVA")),
                    ptrZPct = RelayParsers.cleanNumericField(cell(r, "PTR %Z")),
                    ptrNgrOhms = RelayParsers.cleanNumericField(cell(r, "PTR NGR (Ohms)")),
                    maxNgrEfA = RelayParsers.cleanNumericField(cell(r, "Max NGR EF (A)")),
                    ocPickupA = RelayParsers.cleanNumericField(cell(r, "OC Pick-up (A)")),
                    ocTms = RelayParsers.cleanNumericField(cell(r, "OC TMS")),
                    ocInstA = RelayParsers.cleanNumericField(cell(r, "OC Inst (A)")),
                    efPickupA = RelayParsers.cleanNumericField(cell(r, "EF Pick-up (A)")),
                    efTms = RelayParsers.cleanNumericField(cell(r, "EF TMS")),
                    efInstA = RelayParsers.cleanNumericField(cell(r, "EF Inst (A)")),
                    hierarchy = cell(r, "Hierarchy"),
                    parentRelay = cell(r, "Parent Relay")
                )
                RelayEngine.withComputedPtrDerived(rec)
            }
            return RelayEngine.runHierarchicalAudit(parsed)
        }

        // Format 2: Raw 'Form Responses 1' CSV format with keyword coalescing
        val lowerHeaders = headers.map { it.lowercase(Locale.ROOT) }
        fun coalesce(r: List<String>, keywords: List<String>, exclude: List<String> = emptyList()): String {
            for (idx in lowerHeaders.indices) {
                val hl = lowerHeaders[idx]
                if (exclude.any { hl.contains(it) }) continue
                if (keywords.any { hl.contains(it) }) {
                    val v = r.getOrNull(idx)?.trim() ?: ""
                    val vl = v.lowercase(Locale.ROOT)
                    if (v.isNotEmpty() && vl !in setOf("nan", "none", "null")) {
                        return v
                    }
                }
            }
            return ""
        }

        val parsedRecords = rows.mapNotNull { r ->
            val divVal = coalesce(r, listOf("division", "name of division", "div"))
            if (divVal.isEmpty()) return@mapNotNull null

            val substationRaw = coalesce(
                r,
                listOf("substation", "sub-station", "s/s", "33/11"),
                exclude = listOf("feeder", "code")
            )
            val substationVal = if (substationRaw.isNotEmpty()) substationRaw.uppercase(Locale.ROOT) else "UNSPECIFIED"

            val feederVal = coalesce(
                r,
                listOf("name of feeder", "feeder", "bay"),
                exclude = listOf("voltage", "code")
            )
            if (feederVal.isEmpty()) return@mapNotNull null

            val rawVoltage = coalesce(r, listOf("feeder voltage", "voltage"))
            val voltageVal = if (rawVoltage.isNotEmpty()) RelayParsers.normalizeVoltageLabel(rawVoltage) else "11 kV"

            val rawCt = coalesce(r, listOf("ct rating", "ct ratio", "ct"))
            val ctPri = RelayParsers.parseCtPrimary(rawCt)

            val rawCurve = coalesce(r, listOf("idmt curve", "curve"))
            val curveVal = RelayParsers.normalizeCurveLabel(rawCurve)

            val ocPct = RelayParsers.cleanNumericField(coalesce(r, listOf("oc pick", "idmt oc", "overcurrent pick")))
            val ocTms = RelayParsers.cleanNumericField(
                coalesce(r, listOf("tms value of oc", "oc tms"), exclude = listOf("ef", "earth", "51n", "51g"))
            )
            val ocHsPct = RelayParsers.cleanNumericField(
                coalesce(r, listOf("over current high set", "oc high set", "oc inst"), exclude = listOf("ef", "earth"))
            )

            val efPct = RelayParsers.cleanNumericField(
                coalesce(r, listOf("earth fault percentage", "idmt earth fault", "ef pick"))
            )
            val efTms = RelayParsers.cleanNumericField(
                coalesce(r, listOf("tms value of ef", "ef tms", "earth tms"), exclude = listOf("oc", "overcurrent"))
            )
            val efHsPct = RelayParsers.cleanNumericField(
                coalesce(r, listOf("earth fault high set", "ef high set", "ef inst"), exclude = listOf("oc", "overcurrent"))
            )

            val ocPuAmps = if (ctPri != null && ocPct != null && ocPct > 0.0) {
                RelayEngine.roundTo(ctPri * (ocPct / 100.0), 2)
            } else null
            val ocInstAmps = if (ctPri != null && ocHsPct != null && ocHsPct > 0.0) {
                RelayEngine.roundTo(ctPri * (ocHsPct / 100.0), 2)
            } else null
            val efPuAmps = if (ctPri != null && efPct != null && efPct > 0.0) {
                RelayEngine.roundTo(ctPri * (efPct / 100.0), 2)
            } else null
            val efInstAmps = if (ctPri != null && efHsPct != null && efHsPct > 0.0) {
                RelayEngine.roundTo(ctPri * (efHsPct / 100.0), 2)
            } else null

            val ptrMvaInferred = RelayParsers.inferPtrMvaFromFeeder(feederVal)
            val ngrVal = RelayParsers.cleanNumericField(
                coalesce(r, listOf("ngr", "neutral earth", "neutral resistance", "earthing resistance"))
            )

            val rec = RelayRecord(
                division = divVal,
                substation = substationVal,
                feeder = feederVal,
                voltage = voltageVal,
                ctA = ctPri,
                curve = curveVal,
                ptrMva = ptrMvaInferred,
                ptrZPct = null,
                ptrNgrOhms = ngrVal,
                ocPickupA = ocPuAmps,
                ocTms = ocTms,
                ocInstA = ocInstAmps,
                efPickupA = efPuAmps,
                efTms = efTms,
                efInstA = efInstAmps,
                parentRelay = ""
            )
            RelayEngine.withComputedPtrDerived(rec)
        }

        return RelayEngine.runHierarchicalAudit(parsedRecords)
    }

    private fun escapeCsv(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        if (!needsQuotes) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    private fun fmt(v: Double?): String = if (v == null || v.isNaN()) "" else v.toString()

    fun exportRelaysToCsv(records: List<RelayRecord>): String {
        val sb = StringBuilder()
        sb.appendLine(RelaySchema.COLUMNS.joinToString(",") { escapeCsv(it) })
        for (r in records) {
            val row = listOf(
                r.division, r.substation, r.feeder, r.voltage, fmt(r.ctA), r.curve,
                fmt(r.ptrMva), fmt(r.ptrZPct), fmt(r.ptrNgrOhms), fmt(r.maxNgrEfA),
                fmt(r.ocPickupA), fmt(r.ocTms), fmt(r.ocInstA),
                fmt(r.efPickupA), fmt(r.efTms), fmt(r.efInstA),
                r.hierarchy, r.parentRelay, r.upstreamRef,
                r.ocHsCheck100ms, fmt(r.recOcHsLimitA), r.ocTmsCheck,
                r.efHsCheck100ms, fmt(r.recEfHsLimitA), r.efTmsCheck,
                r.auditNote
            )
            sb.appendLine(row.joinToString(",") { escapeCsv(it) })
        }
        return sb.toString()
    }

    fun exportAnalyticsToCsv(records: List<AnalyticsRecord>): String {
        val headers = listOf(
            "Timestamp", "Division", "Upstream Relay", "Downstream Relay", "Margin (ms)",
            "PTR NGR (Ohms)", "Max NGR EF Ceiling (A)",
            "OC Math Limit (A)", "OC Ceiling Limit (A)", "OC Recommended Limit (A)", "OC Message",
            "EF Math Limit (A)", "EF Ceiling Limit (A)", "EF Recommended Limit (A)", "EF Message"
        )
        val sb = StringBuilder()
        sb.appendLine(headers.joinToString(",") { escapeCsv(it) })
        for (a in records) {
            val row = listOf(
                a.timestamp, a.division, a.upstreamRelay, a.downstreamRelay, a.marginMs.toString(),
                fmt(a.ptrNgrOhms).ifEmpty { "N/A" },
                fmt(a.maxNgrEfCeilingA).ifEmpty { "N/A" },
                fmt(a.ocMathLimitA).ifEmpty { "N/A" },
                fmt(a.ocCeilingLimitA).ifEmpty { "N/A" },
                fmt(a.ocRecommendedLimitA).ifEmpty { "N/A" },
                a.ocMessage,
                fmt(a.efMathLimitA).ifEmpty { "N/A" },
                fmt(a.efCeilingLimitA).ifEmpty { "N/A" },
                fmt(a.efRecommendedLimitA).ifEmpty { "N/A" },
                a.efMessage
            )
            sb.appendLine(row.joinToString(",") { escapeCsv(it) })
        }
        return sb.toString()
    }
}
