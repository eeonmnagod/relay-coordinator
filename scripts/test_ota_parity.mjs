#!/usr/bin/env node
/**
 * Verifies that `ota/relay_engine.js` + `ota/relay_config.json` match
 * `relay_app.py`'s exact math, PTR/NGR calculations, OC+EF auditing, and
 * `ota/manifest.json` SHA-256 digests.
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

// 2. Verify PTR/NGR calculations match Python reference
const stats = engine.calculatePtrNgrAndSc(11.0, 5.0, 7.15, 12.0, 400.0, config);
assert.ok(Math.abs(stats.vLnVolts - 6350.85) < 0.02);
assert.ok(Math.abs(stats.iFlAmps - 262.43) < 0.02);
assert.ok(Math.abs(stats.max3phScA - 3670.38) < 0.05);
assert.ok(Math.abs(stats.maxEfCurrentA - 529.24) < 0.05);
assert.ok(Math.abs(stats.recEfPickupA - 105.85) < 0.05);

// 3. Verify hierarchical dual OC + EF audit with MPPTCL Default + cross-substation link
const sample = [
  {
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "33kV Incomer Line",
    voltage: "33 kV",
    ctA: 400,
    curve: "1.3 Sec curve",
    ocPickupA: 260,
    ocTms: 0.08,
    ocInstA: 1800,
    efPickupA: 60,
    efTms: 0.07,
    efInstA: 600,
    hierarchy: "1. 33kV Incoming",
    parentRelay: "Root / Source"
  },
  {
    division: "Chaurai",
    substation: "BINJHAWADA",
    feeder: "11kV Agriculture Feeder",
    voltage: "11 kV",
    ctA: 200,
    curve: "1.3 Sec curve",
    ocPickupA: 180,
    ocTms: 0.08,
    ocInstA: 3400,
    efPickupA: 40,
    efTms: 0.06,
    efInstA: 450,
    hierarchy: "4. 11kV Feeder",
    parentRelay: "33kV Incomer Line"
  }
];

const audited = engine.runHierarchicalAudit(sample, {}, 0.100, config);
assert.strictEqual(audited.length, 2);
assert.strictEqual(audited[0].upstreamRef, config.mpptclSourceRef);
assert.ok(audited[0].auditNote.includes("[OC]") && audited[0].auditNote.includes("|| [EF]"));
assert.ok(audited[1].ocHsCheck100ms.includes("FAIL"), `Expected OC HS FAIL, got ${audited[1].ocHsCheck100ms}`);

// 4. Verify batched TCC Plot evaluation
const sampleI = [10, 50, 200, 1000, 5000, 25000];
const curves = engine.evaluateTccPlot(audited, 33.0, "OC", sampleI, true, config);
assert.strictEqual(curves.length, 3); // MPPTCL + 2 relays
assert.strictEqual(curves[0].isDashed, true);

console.log(`OTA parity check passed (bundleVersion=${manifest.bundleVersion}, engine=${engine.engineVersion})`);
