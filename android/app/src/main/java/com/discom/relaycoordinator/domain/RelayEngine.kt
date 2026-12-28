package com.discom.relaycoordinator.domain

import com.discom.relaycoordinator.data.ElementAuditResult
import com.discom.relaycoordinator.data.FaultType
import com.discom.relaycoordinator.data.HighSetResult
import com.discom.relaycoordinator.data.PtrStats
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.ota.OtaConfigHolder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Pure Kotlin protection relay math & dual OC+EF hierarchical audit engine.
 * Reads dynamic curve constants, MPPTCL defaults, hierarchy keywords, and thresholds
 * from [OtaConfigHolder.current], and acts as both the JVM-testable engine and the
 * instant fallback when the OTA JS engine is unavailable.
 */
object RelayEngine {

    val CURVE_CONSTANTS: Map<String, Double>
        get() = OtaConfigHolder.current.curveConstants

    private val EXPLICIT_TIER_MAP: Map<String, Int> = mapOf(
        "0. 132kV Source" to 0,
        "1. 33kV Incoming" to 1,
        "2a. 33kV Outgoing" to 2,
        "2b. 33kV PTR Protection" to 2,
        "3. 11kV Main PTR" to 3,
        "4. 11kV Feeder" to 4
    )

    fun roundTo(value: Double, decimals: Int): Double {
        val factor = 10.0.pow(decimals)
        return (value * factor).roundToLong() / factor
    }

    /**
     * IDMT operating time in seconds:
     *   t = (k / (PSM^alpha - 1)) * TMS
     */
    fun calcTime(
        faultCurrent: Double,
        pickupCurrent: Double?,
        tms: Double?,
        curveConstant: Double,
        curveExponent: Double = OtaConfigHolder.current.defaultCurveExponent
    ): Double {
        if (pickupCurrent == null || pickupCurrent == 0.0 || pickupCurrent.isNaN()) {
            return Double.NaN
        }
        val psm = faultCurrent / pickupCurrent
        if (psm <= 1.0 || tms == null || tms == 0.0 || tms.isNaN()) {
            return Double.NaN
        }
        val denom = psm.pow(curveExponent) - 1.0
        if (denom <= 0.0) return Double.NaN
        return (curveConstant / denom) * tms
    }

    fun curveParamsFor(curveName: String): Pair<Double, Double> {
        val cfg = OtaConfigHolder.current
        val k = cfg.curveConstants[curveName] ?: cfg.curveConstants.values.firstOrNull() ?: 0.0607
        val alpha = cfg.curveExponents[curveName] ?: cfg.defaultCurveExponent
        return k to alpha
    }

    fun classifyHierarchyLevel(
        voltageStr: String,
        feederName: String,
        explicitTier: String? = null
    ): Pair<Int, String> {
        val trimmedTier = explicitTier?.trim().orEmpty()
        if (trimmedTier.isNotEmpty()) {
            val mapped = EXPLICIT_TIER_MAP[trimmedTier]
            if (mapped != null) return mapped to trimmedTier
        }

        val cfg = OtaConfigHolder.current
        val v = RelayParsers.parseVoltage(voltageStr)
        val fn = feederName.lowercase(Locale.ROOT)
        return when {
            v >= 100.0 -> 0 to "0. 132kV Source"
            v >= 30.0 -> {
                if (cfg.hvPtrKeywords.any { fn.contains(it) }) {
                    2 to "2b. 33kV PTR Protection"
                } else if (cfg.hvOutgoingKeywords.any { fn.contains(it) }) {
                    2 to "2a. 33kV Outgoing"
                } else {
                    1 to "1. 33kV Incoming"
                }
            }
            else -> {
                if (cfg.lvMainKeywords.any { fn.contains(it) }) {
                    3 to "3. 11kV Main PTR"
                } else {
                    4 to "4. 11kV Feeder"
                }
            }
        }
    }

    fun calculatePtrNgrAndSc(
        vLlKv: Double,
        ptrMva: Double?,
        ptrZPct: Double?,
        ngrOhms: Double?,
        ctPrimary: Double?
    ): PtrStats {
        val efRatio = OtaConfigHolder.current.efPickupRatio
        val sqrt3 = sqrt(3.0)
        val vLnVolts = (vLlKv * 1000.0) / sqrt3

        var iFlAmps: Double? = null
        var iScMax3ph: Double? = null
        if (ptrMva != null && ptrMva > 0.0 && ptrZPct != null && ptrZPct > 0.0) {
            val fl = (ptrMva * 1e6) / (sqrt3 * vLlKv * 1000.0)
            iFlAmps = fl
            iScMax3ph = fl / (ptrZPct / 100.0)
        }

        var iEfMax: Double? = null
        var recEfPickup: Double? = ctPrimary?.let { it * efRatio }
        var plugPct = efRatio * 100.0

        if (ngrOhms != null && ngrOhms > 0.0) {
            val maxEf = vLnVolts / ngrOhms
            iEfMax = maxEf
            recEfPickup = maxEf * efRatio
            if (ctPrimary != null && ctPrimary > 0.0) {
                plugPct = (recEfPickup / ctPrimary) * 100.0
            }
        }

        return PtrStats(
            vLnVolts = roundTo(vLnVolts, 2),
            iFlAmps = iFlAmps?.let { roundTo(it, 2) },
            max3phScA = iScMax3ph?.let { roundTo(it, 2) },
            maxEfCurrentA = iEfMax?.let { roundTo(it, 2) },
            recEfPickupA = recEfPickup?.let { roundTo(it, 2) },
            plugSettingPct = roundTo(plugPct, 2)
        )
    }

    fun is33kvPtrRelay(row: RelayRecord): Boolean {
        val cfg = OtaConfigHolder.current
        val v = RelayParsers.parseVoltage(row.voltage)
        val fn = row.feeder.lowercase(Locale.ROOT)
        return row.hierarchy.contains("33kV PTR") ||
            (v >= 30.0 && cfg.hvPtrKeywords.any { fn.contains(it) })
    }

    fun calculateHighSetLimit(
        upRow: RelayRecord,
        downRow: RelayRecord,
        faultType: FaultType = FaultType.OC,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec,
        maxFc: Double = OtaConfigHolder.current.maxFaultCurrentA
    ): HighSetResult {
        val cfg = OtaConfigHolder.current
        val ft = faultType.key
        val downV = RelayParsers.parseVoltage(downRow.voltage)
        val upV = RelayParsers.parseVoltage(upRow.voltage)
        val transRatio = downV / upV

        if (faultType == FaultType.EF) {
            if (cfg.ignore33kvPtrEf && is33kvPtrRelay(downRow)) {
                return HighSetResult(
                    finalLimitA = null,
                    mathLimitA = null,
                    ceilingLimitA = null,
                    physicalCeilingA = null,
                    transRatio = transRatio,
                    message = "Ignored (33kV PTR Delta side — no EF grading vs 33kV In / MPPTCL)."
                )
            }
            if (cfg.isolateEfByVoltage && downV != upV) {
                return HighSetResult(
                    finalLimitA = null,
                    mathLimitA = null,
                    ceilingLimitA = null,
                    physicalCeilingA = null,
                    transRatio = transRatio,
                    message = "Not Required (Delta-Star PTR isolates zero-sequence EF)."
                )
            }
        }

        val (cDown, aDown) = curveParamsFor(downRow.curve)
        val (cUp, aUp) = curveParamsFor(upRow.curve)

        val downPu = if (faultType == FaultType.OC) downRow.ocPickupA else downRow.efPickupA
        val downTms = if (faultType == FaultType.OC) downRow.ocTms else downRow.efTms
        val upPu = if (faultType == FaultType.OC) upRow.ocPickupA else upRow.efPickupA
        val upTms = if (faultType == FaultType.OC) upRow.ocTms else upRow.efTms

        if (downPu == null || upPu == null || downTms == null || upTms == null ||
            downPu.isNaN() || upPu.isNaN() || downTms.isNaN() || upTms.isNaN()
        ) {
            return HighSetResult(
                finalLimitA = null,
                mathLimitA = null,
                ceilingLimitA = null,
                physicalCeilingA = null,
                transRatio = transRatio,
                message = "$ft Pick-up or TMS missing."
            )
        }

        val physicalCeiling: Double? = if (faultType == FaultType.OC) {
            val upStats = calculatePtrNgrAndSc(upV, upRow.ptrMva, upRow.ptrZPct, upRow.ptrNgrOhms, upRow.ctA)
            val downStats = calculatePtrNgrAndSc(downV, downRow.ptrMva, downRow.ptrZPct, downRow.ptrNgrOhms, downRow.ctA)
            val ceilings = mutableListOf<Double>()
            downStats.max3phScA?.let { ceilings.add(it) }
            upStats.max3phScA?.let { ceilings.add(it / transRatio) }
            ceilings.minOrNull()
        } else {
            null
        }

        val searchUpper = physicalCeiling?.let { min(maxFc, it) } ?: maxFc

        fun getMargin(iDown: Double): Double {
            val iUp = iDown * transRatio
            val tDown = calcTime(iDown, downPu, downTms, cDown, aDown)
            val tUp = calcTime(iUp, upPu, upTms, cUp, aUp)
            if (tDown.isNaN() || tUp.isNaN()) return Double.NaN
            return tUp - tDown
        }

        var low = maxOf(downPu * 1.05, (upPu / transRatio) * 1.05)
        var high = searchUpper
        var mathLimit: Double? = null
        var msg = ""

        val marginMsInt = (marginSec * 1000.0).roundToLong()

        if (low >= high) {
            mathLimit = high
            msg = "$ft bounded by fault ceiling (${high.roundToLong()} A)."
        } else {
            val mLow = getMargin(low)
            val mHigh = getMargin(high)

            when {
                mLow.isNaN() -> {
                    msg = "$ft relays do not operate at low currents."
                }
                mLow < marginSec -> {
                    msg = "$ft grading fails at pick-up (${(mLow * 1000.0).roundToLong()}ms < ${marginMsInt}ms)."
                }
                mHigh > marginSec -> {
                    mathLimit = high
                    msg = "$ft selective up to ${high.roundToLong()} A."
                }
                else -> {
                    var mid = low
                    for (i in 0 until 100) {
                        mid = (low + high) / 2.0
                        val mMid = getMargin(mid)
                        if (mMid.isNaN()) break
                        if (mMid > marginSec) {
                            low = mid
                        } else {
                            high = mid
                        }
                        if (abs(mMid - marginSec) < 0.001) break
                    }
                    mathLimit = mid
                    msg = "$ft ${marginMsInt}ms convergence at ${mathLimit.roundToLong()} A."
                }
            }
        }

        val upstreamInst = if (faultType == FaultType.OC) upRow.ocInstA else upRow.efInstA
        val ceilingLimit = if (upstreamInst != null && upstreamInst > 0.0) {
            upstreamInst / transRatio
        } else {
            null
        }

        var finalLimit = mathLimit
        if (ceilingLimit != null && (finalLimit == null || ceilingLimit < finalLimit)) {
            finalLimit = ceilingLimit
            msg = "$ft capped by Upstream High-Set (${ceilingLimit.roundToLong()} A)."
        }
        if (physicalCeiling != null && (finalLimit == null || physicalCeiling < finalLimit)) {
            finalLimit = physicalCeiling
            val capType = if (faultType == FaultType.EF) "NGR EF" else "%Z SC"
            msg = "$ft capped by PTR $capType limit (${physicalCeiling.roundToLong()} A)."
        }

        return HighSetResult(
            finalLimitA = finalLimit,
            mathLimitA = mathLimit,
            ceilingLimitA = ceilingLimit,
            physicalCeilingA = physicalCeiling,
            transRatio = transRatio,
            message = msg
        )
    }

    fun withComputedPtrDerived(record: RelayRecord): RelayRecord {
        val vKv = RelayParsers.parseVoltage(record.voltage)
        val stats = calculatePtrNgrAndSc(
            vKv, record.ptrMva, record.ptrZPct, record.ptrNgrOhms, record.ctA
        )
        return record.copy(maxNgrEfA = stats.maxEfCurrentA)
    }

    fun resolveExternalUpstreamRow(
        ssUpstreamMap: Map<String, String>,
        ssName: String,
        allRelays: List<RelayRecord>
    ): Pair<RelayRecord, String> {
        val choice = ssUpstreamMap[ssName] ?: RelaySchema.MPPTCL_DEFAULT_LABEL
        if (choice.isBlank() || choice == RelaySchema.MPPTCL_DEFAULT_LABEL) {
            return RelaySchema.MPPTCL_DEFAULT_RELAY to RelaySchema.MPPTCL_SOURCE_REF
        }

        if (choice.contains(" | ")) {
            val targetSs = choice.substringBefore(" | ").trim().uppercase(Locale.ROOT)
            val rest = choice.substringAfter(" | ")
            val targetFdr = rest.substringBeforeLast(" (").trim()
            val match = allRelays.firstOrNull {
                it.substation.trim().uppercase(Locale.ROOT) == targetSs &&
                    it.feeder.trim() == targetFdr
            }
            if (match != null) {
                return match to match.displayLabel
            }
        }

        return RelaySchema.MPPTCL_DEFAULT_RELAY to RelaySchema.MPPTCL_SOURCE_REF
    }

    fun evaluateElementAudit(
        upRow: RelayRecord,
        row: RelayRecord,
        faultType: FaultType = FaultType.OC,
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec,
        ocLimitCap: Double? = null
    ): ElementAuditResult {
        val cfg = OtaConfigHolder.current
        val downV = RelayParsers.parseVoltage(row.voltage)
        val upV = RelayParsers.parseVoltage(upRow.voltage)

        if (faultType == FaultType.EF && cfg.ignore33kvPtrEf && is33kvPtrRelay(row)) {
            return ElementAuditResult(
                recHsLimitA = null,
                hsStatus = "N/A (33kV PTR Delta)",
                tmsStatus = "N/A (33kV PTR Delta)",
                note = "EF entry stored; grading ignored vs 33kV In / MPPTCL (Delta side)."
            )
        }
        if (faultType == FaultType.EF && cfg.isolateEfByVoltage && downV != upV) {
            return ElementAuditResult(
                recHsLimitA = null,
                hsStatus = "N/A (Delta PTR)",
                tmsStatus = "N/A (Delta PTR)",
                note = "Isolated by 33/11kV Delta winding (no EF grading needed)."
            )
        }

        val ft = faultType.key
        val currTms = if (faultType == FaultType.OC) row.ocTms else row.efTms
        val currInst = if (faultType == FaultType.OC) row.ocInstA else row.efInstA
        val upTms = if (faultType == FaultType.OC) upRow.ocTms else upRow.efTms
        val marginMsInt = (marginSec * 1000.0).roundToLong()

        if (currTms == null || currTms.isNaN() || currTms <= 0.0) {
            return ElementAuditResult(
                recHsLimitA = null,
                hsStatus = "FAIL",
                tmsStatus = "FAIL",
                note = "Missing/invalid $ft TMS."
            )
        }

        val hs = calculateHighSetLimit(
            upRow = upRow,
            downRow = row,
            faultType = faultType,
            marginSec = marginSec
        )
        var finalLimit = hs.finalLimitA
        var msg = hs.message

        if (cfg.capEfByOcHs && faultType == FaultType.EF && finalLimit != null && ocLimitCap != null && finalLimit > ocLimitCap) {
            finalLimit = ocLimitCap
            msg = "EF capped by OC HS limit (${ocLimitCap.roundToLong()} A)."
        }

        var tmsFail = false
        val notes = mutableListOf<String>()
        when {
            msg.contains("fails at pick-up", ignoreCase = true) -> {
                tmsFail = true
                notes.add("$ft TMS margin < ${marginMsInt}ms at pick-up.")
            }
            upTms != null && row.voltage == upRow.voltage && currTms >= upTms -> {
                tmsFail = true
                notes.add(String.format(Locale.US, "%s TMS %.4f >= upstream %.4f.", ft, currTms, upTms))
            }
            finalLimit == null -> {
                tmsFail = true
                notes.add(msg)
            }
        }
        val tmsStatus = if (tmsFail) "FAIL" else "PASS"

        val hsStatus: String
        if (currInst == null || currInst.isNaN() || currInst <= 0.0) {
            if (finalLimit != null) {
                hsStatus = "PASS (No HS)"
                notes.add("Set $ft HS <= ${finalLimit.roundToLong()}A if enabled.")
            } else {
                hsStatus = "FAIL"
                notes.add("No safe $ft HS limit.")
            }
        } else {
            when {
                finalLimit == null -> {
                    hsStatus = "FAIL"
                    notes.add("Existing $ft HS ${currInst.roundToLong()}A unsafe ($msg)")
                }
                currInst <= finalLimit * cfg.hsToleranceMultiplier -> {
                    hsStatus = "PASS (${currInst.roundToLong()}A <= ${finalLimit.roundToLong()}A)"
                }
                else -> {
                    hsStatus = "FAIL (${currInst.roundToLong()}A > ${finalLimit.roundToLong()}A)"
                    notes.add("Reduce $ft HS from ${currInst.roundToLong()}A to <= ${finalLimit.roundToLong()}A.")
                }
            }
        }

        val recVal = finalLimit?.let { roundTo(it, 1) }
        return ElementAuditResult(
            recHsLimitA = recVal,
            hsStatus = hsStatus,
            tmsStatus = tmsStatus,
            note = if (notes.isNotEmpty()) notes.joinToString(" | ") else msg
        )
    }

    fun runHierarchicalAudit(
        records: List<RelayRecord>,
        ssUpstreamMap: Map<String, String> = emptyMap(),
        marginSec: Double = OtaConfigHolder.current.defaultMarginSec
    ): List<RelayRecord> {
        if (records.isEmpty()) return emptyList()

        data class TieredRow(val tierNum: Int, val record: RelayRecord)

        val initialized = records.map { raw ->
            val (tNum, tLabel) = classifyHierarchyLevel(raw.voltage, raw.feeder, raw.hierarchy)
            TieredRow(
                tierNum = tNum,
                record = raw.copy(
                    hierarchy = tLabel,
                    parentRelay = raw.parentRelay.trim(),
                    upstreamRef = "Root / Source",
                    ocHsCheck100ms = "N/A",
                    recOcHsLimitA = null,
                    ocTmsCheck = "PASS",
                    efHsCheck100ms = "N/A",
                    recEfHsLimitA = null,
                    efTmsCheck = "PASS",
                    auditNote = "Top-level relay."
                )
            )
        }.sortedWith(
            compareBy<TieredRow>({ it.record.substation }, { it.tierNum }, { it.record.feeder })
        )

        val allSortedRecords = initialized.map { it.record }
        val grouped = initialized.groupBy { it.record.substation }
        val result = mutableListOf<RelayRecord>()

        for ((ssName, group) in grouped) {
            for (tiered in group) {
                var row = tiered.record
                val currTier = tiered.tierNum
                val parentName = row.parentRelay.trim()
                var upRow: RelayRecord? = null
                var upLabel = ""

                if (parentName.isNotEmpty() && parentName != "Root / Source") {
                    val match = group.firstOrNull { it.record.feeder.trim() == parentName }?.record
                    if (match != null) {
                        upRow = match
                        upLabel = "${match.feeder} (${match.voltage})"
                    }
                }

                if (upRow == null) {
                    val upstreamCandidates = group.filter { it.tierNum < currTier }
                    if (upstreamCandidates.isNotEmpty()) {
                        val immediateUpTier = upstreamCandidates.maxOf { it.tierNum }
                        val match = upstreamCandidates.first { it.tierNum == immediateUpTier }.record
                        upRow = match
                        upLabel = "${match.feeder} (${match.voltage})"
                    }
                }

                if (upRow == null) {
                    if (row.division.trim().uppercase(Locale.ROOT) == "MPPTCL") {
                        result.add(
                            row.copy(
                                upstreamRef = "MPPTCL Grid Source",
                                ocHsCheck100ms = "SOURCE",
                                efHsCheck100ms = "SOURCE",
                                auditNote = "MPPTCL reference source relay (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000)."
                            )
                        )
                        continue
                    }
                    val (extRow, extLabel) = resolveExternalUpstreamRow(ssUpstreamMap, ssName, allSortedRecords)
                    upRow = extRow
                    upLabel = extLabel
                }

                val ocAudit = evaluateElementAudit(
                    upRow = upRow,
                    row = row,
                    faultType = FaultType.OC,
                    marginSec = marginSec
                )
                val efAudit = evaluateElementAudit(
                    upRow = upRow,
                    row = row,
                    faultType = FaultType.EF,
                    marginSec = marginSec,
                    ocLimitCap = ocAudit.recHsLimitA
                )

                row = row.copy(
                    upstreamRef = upLabel,
                    recOcHsLimitA = ocAudit.recHsLimitA,
                    ocHsCheck100ms = ocAudit.hsStatus,
                    ocTmsCheck = ocAudit.tmsStatus,
                    recEfHsLimitA = efAudit.recHsLimitA,
                    efHsCheck100ms = efAudit.hsStatus,
                    efTmsCheck = efAudit.tmsStatus,
                    auditNote = "[OC] ${ocAudit.note} || [EF] ${efAudit.note}"
                )
                result.add(row)
            }
        }

        return result
    }
}
