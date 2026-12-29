package com.discom.relaycoordinator.data

/**
 * Sample DISCOM 33/11kV substation dataset matching the latest relay_app.py hierarchy:
 *  - MPPTCL Default Source -> BINJHAWADA (33kV Incoming -> 33kV Outgoing + 33kV PTR -> 11kV Main PTR -> 11kV Feeders)
 *  - CHAND (demonstrates cross-substation 33kV link option & 3.0 Sec IEC curve)
 *  - Includes intentional PASS and FAIL conditions for instant offline testing.
 */
object SampleData {
    fun sampleSubstations(): List<RelayRecord> = listOf(
        // Substation 1: BINJHAWADA
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "33kV Incomer Line",
            voltage = "33 kV",
            ctA = 400.0,
            curve = "1.3 Sec curve",
            ocPickupA = 260.0,
            ocTms = 0.08,
            ocInstA = 1800.0,
            efPickupA = 60.0,
            efTms = 0.07,
            efInstA = 600.0,
            hierarchy = "1. 33kV Incoming",
            parentRelay = "Root / Source"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "33kV Chand Outgoing",
            voltage = "33 kV",
            ctA = 300.0,
            curve = "1.3 Sec curve",
            ocPickupA = 210.0,
            ocTms = 0.06,
            ocInstA = 1400.0,
            efPickupA = 50.0,
            efTms = 0.05,
            efInstA = 450.0,
            hierarchy = "2a. 33kV Outgoing",
            parentRelay = "33kV Incomer Line"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "33kV 5MVA PTR-1 HV",
            voltage = "33 kV",
            ctA = 200.0,
            curve = "1.3 Sec curve",
            ptrMva = 5.0,
            ptrZPct = 7.15,
            ocPickupA = 120.0,
            ocTms = 0.06,
            ocInstA = 1000.0,
            efPickupA = 40.0,
            efTms = 0.05,
            efInstA = 400.0,
            hierarchy = "2b. 33kV PTR Protection",
            parentRelay = "33kV Incomer Line"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "11kV PTR-1 Main Incomer",
            voltage = "11 kV",
            ctA = 400.0,
            curve = "1.3 Sec curve",
            ptrMva = 5.0,
            ptrZPct = 7.15,
            ptrNgrOhms = 12.0,
            ocPickupA = 320.0,
            ocTms = 0.14,
            ocInstA = 2800.0,
            efPickupA = 105.0,
            efTms = 0.12,
            efInstA = 500.0,
            hierarchy = "3. 11kV Main PTR",
            parentRelay = "33kV 5MVA PTR-1 HV"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "11kV Town Feeder",
            voltage = "11 kV",
            ctA = 200.0,
            curve = "1.3 Sec curve",
            ocPickupA = 160.0,
            ocTms = 0.06,
            ocInstA = 1400.0,
            efPickupA = 40.0,
            efTms = 0.05,
            efInstA = 300.0,
            hierarchy = "4. 11kV Feeder",
            parentRelay = "11kV PTR-1 Main Incomer"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "BINJHAWADA",
            feeder = "11kV Agriculture Feeder",
            voltage = "11 kV",
            ctA = 200.0,
            curve = "1.3 Sec curve",
            ocPickupA = 180.0,
            ocTms = 0.08,
            ocInstA = 3400.0, // Intentionally high to trigger 100ms HS FAIL alert
            efPickupA = 40.0,
            efTms = 0.06,
            efInstA = 450.0,
            hierarchy = "4. 11kV Feeder",
            parentRelay = "11kV PTR-1 Main Incomer"
        ),
        // Substation 2: CHAND (3.0 Sec IEC curve, can be linked downstream of BINJHAWADA Outgoing)
        RelayRecord(
            division = "Chaurai",
            substation = "CHAND",
            feeder = "33kV Incoming Bay",
            voltage = "33 kV",
            ctA = 400.0,
            curve = "3.0 Sec curve",
            ocPickupA = 240.0,
            ocTms = 0.07,
            ocInstA = 1600.0,
            efPickupA = 60.0,
            efTms = 0.06,
            efInstA = 500.0,
            hierarchy = "1. 33kV Incoming",
            parentRelay = "Root / Source"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "CHAND",
            feeder = "11kV 8MVA PTR Main",
            voltage = "11 kV",
            ctA = 600.0,
            curve = "3.0 Sec curve",
            ptrMva = 8.0,
            ptrZPct = 8.0,
            ptrNgrOhms = 10.0,
            ocPickupA = 480.0,
            ocTms = 0.16,
            ocInstA = 3600.0,
            efPickupA = 127.0,
            efTms = 0.14,
            efInstA = 600.0,
            hierarchy = "3. 11kV Main PTR",
            parentRelay = "33kV Incoming Bay"
        ),
        RelayRecord(
            division = "Chaurai",
            substation = "CHAND",
            feeder = "11kV Hospital Express",
            voltage = "11 kV",
            ctA = 300.0,
            curve = "3.0 Sec curve",
            ocPickupA = 240.0,
            ocTms = 0.18, // Intentionally >= upstream 0.16 on same voltage to show TMS FAIL
            ocInstA = null,
            efPickupA = 60.0,
            efTms = 0.06,
            efInstA = null,
            hierarchy = "4. 11kV Feeder",
            parentRelay = "11kV 8MVA PTR Main"
        )
    )
}
