package com.discom.relaycoordinator

import com.discom.relaycoordinator.data.FaultType
import com.discom.relaycoordinator.data.RelayRecord
import com.discom.relaycoordinator.data.RelaySchema
import com.discom.relaycoordinator.data.SampleData
import com.discom.relaycoordinator.domain.CsvCodec
import com.discom.relaycoordinator.domain.RelayEngine
import com.discom.relaycoordinator.domain.RelayParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies exact mathematical, parsing, MPPTCL default, hierarchy, dual OC+EF auditing,
 * and CSV parity with the latest relay_app.py.
 */
class RelayEngineTest {

    @Test
    fun cleanNumericField_handlesFieldTyposAndBlanks() {
        assertEquals(0.03, RelayParsers.cleanNumericField("O.03")!!, 1e-6)
        assertEquals(0.0, RelayParsers.cleanNumericField("O")!!, 1e-6)
        assertEquals(120.0, RelayParsers.cleanNumericField("120%")!!, 1e-6)
        assertEquals(0.05, RelayParsers.cleanNumericField("0.O5")!!, 1e-6)
        assertNull(RelayParsers.cleanNumericField("No relay"))
        assertNull(RelayParsers.cleanNumericField("  "))
        assertNull(RelayParsers.cleanNumericField("-"))
        assertNull(RelayParsers.cleanNumericField("N/A"))
    }

    @Test
    fun parseCtPrimary_handlesRatioAndPlainValues() {
        assertEquals(400.0, RelayParsers.parseCtPrimary("400/1")!!, 1e-6)
        assertEquals(200.0, RelayParsers.parseCtPrimary("200 / 5 A")!!, 1e-6)
        assertEquals(600.0, RelayParsers.parseCtPrimary("600")!!, 1e-6)
        assertNull(RelayParsers.parseCtPrimary(""))
    }

    @Test
    fun normalizeLabels_matchPythonRules() {
        assertEquals("132 kV", RelayParsers.normalizeVoltageLabel("132KV Feeder"))
        assertEquals("33 kV", RelayParsers.normalizeVoltageLabel("33 kV"))
        assertEquals("11 kV", RelayParsers.normalizeVoltageLabel("11kv"))
        assertEquals("11 kV", RelayParsers.normalizeVoltageLabel("unknown"))

        assertEquals("1.3 Sec curve", RelayParsers.normalizeCurveLabel("1,3 sec"))
        assertEquals("1.3 Sec curve", RelayParsers.normalizeCurveLabel("1.3 Sec curve"))
        assertEquals("3.0 Sec curve", RelayParsers.normalizeCurveLabel("3 sec IDMT"))
        assertEquals("3.0 Sec curve", RelayParsers.normalizeCurveLabel("3.0"))
        assertEquals("1.3 Sec curve", RelayParsers.normalizeCurveLabel("SI"))
    }

    @Test
    fun classifyHierarchyLevel_mapsAllTiersAndExplicitRoles() {
        assertEquals(0 to "0. 132kV Source", RelayEngine.classifyHierarchyLevel("132 kV", "Source"))
        assertEquals(1 to "1. 33kV Incoming", RelayEngine.classifyHierarchyLevel("33 kV", "33kV Line Incomer"))
        assertEquals(2 to "2a. 33kV Outgoing", RelayEngine.classifyHierarchyLevel("33 kV", "33kV Outgoing Tie"))
        assertEquals(2 to "2b. 33kV PTR Protection", RelayEngine.classifyHierarchyLevel("33 kV", "33kV 5MVA PTR-1"))
        assertEquals(3 to "3. 11kV Main PTR", RelayEngine.classifyHierarchyLevel("11 kV", "11kv main"))
        assertEquals(4 to "4. 11kV Feeder", RelayEngine.classifyHierarchyLevel("11 kV", "Town Feeder"))

        assertEquals(
            2 to "2a. 33kV Outgoing",
            RelayEngine.classifyHierarchyLevel("33 kV", "Bay-X", explicitTier = "2a. 33kV Outgoing")
        )
    }

    @Test
    fun calcTime_matchesPythonIdmtFormula() {
        val expected = (0.0607 / (Math.pow(5.0, 0.02) - 1.0)) * 0.1
        val actual = RelayEngine.calcTime(1000.0, 200.0, 0.1, 0.0607)
        assertEquals(expected, actual, 1e-9)

        assertTrue(RelayEngine.calcTime(200.0, 200.0, 0.1, 0.0607).isNaN())
        assertTrue(RelayEngine.calcTime(100.0, 200.0, 0.1, 0.0607).isNaN())
        assertTrue(RelayEngine.calcTime(500.0, 0.0, 0.1, 0.0607).isNaN())
        assertTrue(RelayEngine.calcTime(500.0, 200.0, null, 0.0607).isNaN())
    }

    @Test
    fun ptrNgrAndSc_matchesPythonReferenceValues() {
        val stats = RelayEngine.calculatePtrNgrAndSc(11.0, 5.0, 7.15, 12.0, 400.0)
        assertEquals(6350.85, stats.vLnVolts, 0.02)
        assertEquals(262.43, stats.iFlAmps!!, 0.02)
        assertEquals(3670.38, stats.max3phScA!!, 0.05)
        assertEquals(529.24, stats.maxEfCurrentA!!, 0.05)
        assertEquals(105.85, stats.recEfPickupA!!, 0.05)
        assertEquals(26.46, stats.plugSettingPct, 0.05)
    }

    @Test
    fun calculateHighSetLimit_appliesTransformerReflectionAndCeilings() {
        val upPtr = RelayRecord(
            substation = "TEST",
            feeder = "33kV 5MVA PTR",
            voltage = "33 kV",
            ctA = 200.0,
            curve = "1.3 Sec curve",
            ptrMva = 5.0,
            ptrZPct = 7.15,
            ocPickupA = 120.0,
            ocTms = 0.28,
            ocInstA = 1000.0
        )
        val downMain = RelayRecord(
            substation = "TEST",
            feeder = "11kV Main",
            voltage = "11 kV",
            ctA = 400.0,
            curve = "1.3 Sec curve",
            ptrMva = 5.0,
            ptrZPct = 7.15,
            ocPickupA = 320.0,
            ocTms = 0.18,
            ocInstA = 2800.0
        )

        val res = RelayEngine.calculateHighSetLimit(upPtr, downMain, FaultType.OC, marginSec = 0.100)
        assertEquals(11.0 / 33.0, res.transRatio, 1e-6)
        assertNotNull(res.finalLimitA)
        assertEquals(3000.0, res.ceilingLimitA!!, 0.5)
        assertTrue(res.finalLimitA!! <= 3000.0)
        assertTrue(res.message.startsWith("OC "))
    }

    @Test
    fun evaluateElementAudit_capsEfLimitByOcLimit() {
        val up = RelayRecord(
            substation = "SS", feeder = "33kV In", voltage = "33 kV", curve = "1.3 Sec curve",
            ocPickupA = 300.0, ocTms = 0.10,
            efPickupA = 80.0, efTms = 0.10
        )
        val down = RelayRecord(
            substation = "SS", feeder = "33kV Out", voltage = "33 kV", curve = "1.3 Sec curve",
            ocPickupA = 200.0, ocTms = 0.06, ocInstA = 500.0,
            efPickupA = 40.0, efTms = 0.06, efInstA = 600.0
        )
        val efAudit = RelayEngine.evaluateElementAudit(
            upRow = up,
            row = down,
            faultType = FaultType.EF,
            marginSec = 0.100,
            ocLimitCap = 300.0
        )
        assertEquals(300.0, efAudit.recHsLimitA!!, 0.1)
        assertTrue(efAudit.hsStatus.startsWith("FAIL"))
        assertTrue(efAudit.note.contains("Reduce EF HS"))
    }

    @Test
    fun runHierarchicalAudit_auditsBothOcAndEfWithMpptclAndCrossLinks() {
        val sample = SampleData.sampleSubstations().map { RelayEngine.withComputedPtrDerived(it) }
        val linkMap = mapOf("CHAND" to "BINJHAWADA | 33kV Chand Outgoing (33 kV)")
        val audited = RelayEngine.runHierarchicalAudit(sample, ssUpstreamMap = linkMap)
        assertEquals(9, audited.size)

        val binjIn = audited.first { it.substation == "BINJHAWADA" && it.feeder == "33kV Incomer Line" }
        assertEquals(RelaySchema.MPPTCL_SOURCE_REF, binjIn.upstreamRef)
        assertTrue(binjIn.auditNote.contains("[OC]"))
        assertTrue(binjIn.auditNote.contains("|| [EF]"))

        val chandIn = audited.first { it.substation == "CHAND" && it.feeder == "33kV Incoming Bay" }
        assertEquals("BINJHAWADA - 33kV Chand Outgoing (33 kV)", chandIn.upstreamRef)
        assertEquals("FAIL", chandIn.ocTmsCheck) // OC TMS 0.07 >= upstream 0.06 on same 33kV
        assertEquals("FAIL", chandIn.efTmsCheck) // EF TMS 0.06 >= upstream 0.05 on same 33kV

        val ptr33 = audited.first { it.feeder == "33kV 5MVA PTR-1 HV" }
        assertEquals("N/A (33kV PTR Delta)", ptr33.efHsCheck100ms)
        assertEquals("N/A (33kV PTR Delta)", ptr33.efTmsCheck)
        assertNull(ptr33.recEfHsLimitA)

        val main11 = audited.first { it.feeder == "11kV PTR-1 Main Incomer" }
        assertEquals("N/A (Delta PTR)", main11.efHsCheck100ms)
        assertEquals("N/A (Delta PTR)", main11.efTmsCheck)

        val agri = audited.first { it.feeder == "11kV Agriculture Feeder" }
        assertTrue("Expected OC HS FAIL on Agriculture Feeder, got: ${agri.ocHsCheck100ms}", agri.ocHsCheck100ms.contains("FAIL"))

        val hospital = audited.first { it.feeder == "11kV Hospital Express" }
        assertEquals("FAIL", hospital.ocTmsCheck)

        val town = audited.first { it.feeder == "11kV Town Feeder" }
        assertTrue("Expected OC HS PASS on Town Feeder, got: ${town.ocHsCheck100ms}", town.ocHsCheck100ms.contains("PASS"))
        assertEquals("PASS", town.ocTmsCheck)
        assertNotNull(town.recEfHsLimitA)
    }

    @Test
    fun runHierarchicalAudit_marksMpptclDivisionAsSourceForBothOcAndEf() {
        val mpptcl = RelaySchema.MPPTCL_DEFAULT_RELAY.copy(id = 1L)
        val audited = RelayEngine.runHierarchicalAudit(listOf(mpptcl))
        assertEquals(1, audited.size)
        assertEquals("SOURCE", audited[0].ocHsCheck100ms)
        assertEquals("SOURCE", audited[0].efHsCheck100ms)
        assertEquals("MPPTCL Grid Source", audited[0].upstreamRef)
    }

    @Test
    fun csvCodec_parsesRawFormResponsesAndRoundTripsDualAuditColumns() {
        val rawFormCsv = """
            Timestamp,Name of Division,Substation,Name of Feeder,Feeder Voltage,CT Rating,IDMT Curve,OC Pick up %,TMS value of OC,Over Current High Set %,Earth Fault Percentage,TMS value of EF
            2026-01-01,Chaurai,Binjhawada,33kV Incomer,33 kV,400/1,1.3,65%,0.08,450%,15%,0.07
            2026-01-01,Chaurai,Binjhawada,11kV Main,11 kV,400/1,1.3,80%,O.15,700%,20%,0.12
        """.trimIndent()

        val parsedRaw = CsvCodec.parseRelayCsv(rawFormCsv)
        assertEquals(2, parsedRaw.size)
        assertEquals("BINJHAWADA", parsedRaw[0].substation)
        assertEquals(260.0, parsedRaw[0].ocPickupA!!, 0.01)
        assertEquals(0.15, parsedRaw[1].ocTms!!, 0.001)

        val withParent = parsedRaw.map { r ->
            if (r.feeder == "11kV Main") r.copy(hierarchy = "3. 11kV Main PTR", parentRelay = "33kV Incomer")
            else r.copy(hierarchy = "1. 33kV Incoming", parentRelay = "Root / Source")
        }
        val exported = CsvCodec.exportRelaysToCsv(withParent)
        assertTrue(exported.contains("100ms OC HS Check"))
        assertTrue(exported.contains("100ms EF HS Check"))
        assertTrue(exported.contains("Rec. OC HS <= (A)"))
        assertTrue(exported.contains("Rec. EF HS <= (A)"))
        assertTrue(exported.contains("Parent Relay"))

        val reimported = CsvCodec.parseRelayCsv(exported)
        assertEquals(2, reimported.size)
        val main = reimported.first { it.feeder == "11kV Main" }
        assertEquals("3. 11kV Main PTR", main.hierarchy)
        assertEquals("33kV Incomer", main.parentRelay)
    }

    @Test
    fun otaConfig_parsesAndDynamicallyUpdatesCurvesAndMpptclDefaults() {
        val original = com.discom.relaycoordinator.ota.OtaConfigHolder.current
        try {
            val customJson = """
                {
                  "schemaVersion": 1,
                  "defaultMarginSec": 0.15,
                  "curveConstants": {
                    "1.3 Sec curve": 0.0607,
                    "Custom Inverse": 0.25
                  },
                  "mpptclDefaultLabel": "Custom MPPTCL 500A",
                  "mpptclDefaultRelay": {
                    "division": "MPPTCL",
                    "substation": "MPPTCL_132KV_SS",
                    "feeder": "33kV Custom Source",
                    "voltage": "33 kV",
                    "ctA": 500.0,
                    "curve": "1.3 Sec curve",
                    "ocPickupA": 400.0,
                    "ocTms": 0.12,
                    "efPickupA": 100.0,
                    "efTms": 0.11
                  }
                }
            """.trimIndent()

            val parsed = com.discom.relaycoordinator.ota.OtaRelayConfig.fromJson(customJson)
            com.discom.relaycoordinator.ota.OtaConfigHolder.current = parsed

            assertEquals(0.15, RelaySchema.configSnapshot().defaultMarginSec, 1e-6)
            assertEquals(0.25, RelayEngine.CURVE_CONSTANTS["Custom Inverse"]!!, 1e-6)
            assertEquals(400.0, RelaySchema.MPPTCL_DEFAULT_RELAY.ocPickupA!!, 1e-6)
            assertEquals("Custom MPPTCL 500A", RelaySchema.MPPTCL_DEFAULT_LABEL)

            val manifest = com.discom.relaycoordinator.ota.OtaManifest.fromJson(
                """{"schemaVersion":1,"bundleVersion":7,"sourceCommit":"abc1234","configSha256":"deadbeef","engineSha256":"cafebabe"}"""
            )
            assertEquals(7, manifest.bundleVersion)
            assertEquals("abc1234", manifest.sourceCommit)
        } finally {
            com.discom.relaycoordinator.ota.OtaConfigHolder.current = original
        }
    }
}
