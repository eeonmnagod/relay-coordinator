#!/usr/bin/env node
/**
 * Verifies that `ota/relay_engine.js` + `ota/relay_config.json` match
 * `relay_app.py`'s exact math, PTR SC calculations, Dyn11 EF isolation,
 * 33kV PTR EF ignore behavior, EF TCC Plot rules, and `ota/manifest.json` SHA-256 digests.
 */
import assert from "node:assert";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const __dirname = path.dirname(fileURLToPath(import.meta.url));

const root = path.resolve(__dirname, "..");
const otaDir = path.join(root, "ota");

const manifest = JSON.parse(fs.readFileSync(path.join(otaDir, "manifest.json"), "utf8"));
const configRaw = fs.readFileSync(path.join(otaDir, manifest.configFile), "utf8");
const engineRaw = fs.readFileSync(path.join(otaDir, manifest.engineFile), "utf8");

function sha256(buf) {
  return crypto.createHash("sha256").update(buf, "utf8").digest("hex");
}

assert.strictEqual(sha256(configRaw), manifest.configSha256, "Config SHA-256 mismatch");
assert.strictEqual(sha256(engineRaw), manifest.engineSha256, "Engine SHA-256 mismatch");

const config = JSON.parse(configRaw);
const engine = require(path.join(otaDir, manifest.engineFile));

// 1. Verify IDMT formula matches Python: (0.0607 / (5^0.02 - 1)) * 0.1
const expectedTime = (0.0607 / (Math.pow(5.0, 0.02) - 1)) * 0.1;
const actualTime = engine.calcTime(1000, 200, 0.1, config.curveConstants["1.3 Sec curve"], 0.02);
assert.ok(Math.abs(actualTime - expectedTime) < 1e-9, `calcTime mismatch: ${actualTime} vs ${expectedTime}`);

// 2. Verify PTR SC calculation matches Python calculate_ptr_sc(11.0, 5.0, 7.15)
const sc = engine.calculatePtrSc(11.0, 5.0, 7.15);
assert.ok(Math.abs(sc.iFlAmps - 262.43) < 0.02);
assert.ok(Math.abs(sc.max3phScA - 3670.38) < 0.05);

// 3. Verify hierarchical audit:
//    - 33kV Incomer grades OC & EF against MPPTCL
//    - 33kV PTR ignores EF grading ("N/A (33kV PTR Delta)")
//    - 11kV Main PTR isolates EF across Dyn11 ("N/A (Delta PTR)")
//    - 11kV Feeder grades OC & EF against 11kV Main PTR
const sample = [
  {
    id: 1,
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "33kV Incomer Line",
    voltage: "33 kV",
    ctA: 400,
    curve: "1.3 Sec curve",
    ocPickupA: 260, ocTms: 0.08, ocInstA: 1800,
    efPickupA: 60, efTms: 0.07, efInstA: 600,
    hierarchy: "1. 33kV Incoming",
    parentRelay: "Root / Source"
  },
  {
    id: 2,
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "33kV 5MVA PTR-1 HV",
    voltage: "33 kV",
    ctA: 200,
    curve: "1.3 Sec curve",
    ptrMva: 5.0, ptrZPct: 7.15,
    ocPickupA: 120, ocTms: 0.06, ocInstA: 1000,
    efPickupA: 40, efTms: 0.05, efInstA: 400,
    hierarchy: "2b. 33kV PTR Protection",
    parentRelay: "33kV Incomer Line"
  },
  {
    id: 3,
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "11kV PTR-1 Main Incomer",
    voltage: "11 kV",
    ctA: 400,
    curve: "1.3 Sec curve",
    ptrMva: 5.0, ptrZPct: 7.15,
    ocPickupA: 320, ocTms: 0.14, ocInstA: 2800,
    efPickupA: 105, efTms: 0.12, efInstA: 500,
    hierarchy: "3. 11kV Main PTR",
    parentRelay: "33kV 5MVA PTR-1 HV"
  },
  {
    id: 4,
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "11kV Agriculture Feeder",
    voltage: "11 kV",
    ctA: 200,
    curve: "1.3 Sec curve",
    ocPickupA: 180, ocTms: 0.08, ocInstA: 3400,
    efPickupA: 40, efTms: 0.06, efInstA: 450,
    hierarchy: "4. 11kV Feeder",
    parentRelay: "11kV PTR-1 Main Incomer"
  }
];

const audited = engine.runHierarchicalAudit(sample, {}, 0.100, config);
assert.strictEqual(audited.length, 4);

const inc = audited.find((r) => r.id === 1);
assert.strictEqual(inc.upstreamRef, config.mpptclSourceRef);
assert.ok(inc.auditNote.includes("[OC]") && inc.auditNote.includes("|| [EF]"));

const ptr33 = audited.find((r) => r.id === 2);
assert.strictEqual(ptr33.efHsCheck100ms, "N/A (33kV PTR Delta)");
assert.strictEqual(ptr33.efTmsCheck, "N/A (33kV PTR Delta)");

const main11 = audited.find((r) => r.id === 3);
assert.strictEqual(main11.efHsCheck100ms, "N/A (Delta PTR)");
assert.strictEqual(main11.efTmsCheck, "N/A (Delta PTR)");

const agri = audited.find((r) => r.id === 4);
assert.ok(agri.ocHsCheck100ms.includes("FAIL"), `Expected OC HS FAIL, got ${agri.ocHsCheck100ms}`);
assert.ok(agri.efTmsCheck === "PASS" || agri.efTmsCheck === "FAIL");

// 4. Verify EF TCC Plot filtering:
//    - At 11kV base: MPPTCL excluded, 33kV excluded -> only 11kV Main + 11kV Feeder (2 curves)
//    - At 33kV base: MPPTCL included, 33kV Incomer included, 33kV PTR excluded -> 2 curves
const sampleI = [10, 50, 200, 1000, 5000, 25000];
const ocCurves33 = engine.evaluateTccPlot(audited, 33.0, "OC", sampleI, true, config);
assert.strictEqual(ocCurves33.length, 5); // MPPTCL + 4 relays

const efCurves11 = engine.evaluateTccPlot(audited, 11.0, "EF", sampleI, true, config);
assert.strictEqual(efCurves11.length, 2); // Only 11kV Main & 11kV Feeder

const efCurves33 = engine.evaluateTccPlot(audited, 33.0, "EF", sampleI, true, config);
assert.strictEqual(efCurves33.length, 2); // MPPTCL + 33kV Incomer (33kV PTR excluded!)

console.log(`OTA parity check passed (bundleVersion=${manifest.bundleVersion}, engine=${engine.engineVersion})`);
