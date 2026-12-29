/**
 * DISCOM Relay Coordinator - Over-The-Air (OTA) JavaScript Calculation & Audit Engine
 *
 * Synced with latest relay_app.py:
 * - Dyn11 Delta-Star PTR zero-sequence EF isolation (EF only within same voltage level)
 * - 33kV PTR Delta side EF grading ignored vs 33kV Incoming / MPPTCL
 * - PTR MVA + %Z 3-phase through-fault SC ceiling for OC
 * - EF TCC plots isolated to selected base voltage and exclude 33kV PTR Delta bays
 */
(function (globalScope) {
  "use strict";

  function toNum(v) {
    if (v === null || v === undefined || v === "") return NaN;
    var n = Number(v);
    return Number.isFinite(n) ? n : NaN;
  }

  function roundTo(value, decimals) {
    if (!Number.isFinite(value)) return null;
    var factor = Math.pow(10, decimals);
    return Math.round(value * factor) / factor;
  }

  function parseVoltage(vStr) {
    if (vStr === null || vStr === undefined) return 11.0;
    var cleaned = String(vStr).toLowerCase().replace(/kv/g, "").trim();
    var parsed = parseFloat(cleaned);
    return Number.isFinite(parsed) ? parsed : 11.0;
  }

  function is33kvPtrRelay(row, config) {
    var v = parseVoltage(row && row.voltage);
    var role = String((row && row.hierarchy) || "");
    var fn = String((row && row.feeder) || "").toLowerCase();
    var kw = (config && config.hierarchyKeywords) || {};
    var kw33Ptr = kw.hvPtr || ["ptr", "mva", "trafo", "transformer", "tx"];
    return (
      role.indexOf("33kV PTR") !== -1 ||
      (v >= 30 && kw33Ptr.some(function (k) { return fn.indexOf(k) !== -1; }))
    );
  }

  function getCurveParams(curveName, config) {
    var constants = (config && config.curveConstants) || {
      "1.3 Sec curve": 0.0607,
      "3.0 Sec curve": 0.14
    };
    var exponents = (config && config.curveExponents) || {};
    var k = Object.prototype.hasOwnProperty.call(constants, curveName)
      ? Number(constants[curveName])
      : Number(constants["1.3 Sec curve"] || 0.0607);
    var alpha = Object.prototype.hasOwnProperty.call(exponents, curveName)
      ? Number(exponents[curveName])
      : Number((config && config.defaultCurveExponent) || 0.02);
    return { k: k, alpha: alpha };
  }

  function calcTime(faultCurrent, pickupCurrent, tms, curveConstant, curveExponent) {
    var pu = toNum(pickupCurrent);
    var tmsVal = toNum(tms);
    var fc = toNum(faultCurrent);
    if (!Number.isFinite(pu) || pu === 0 || !Number.isFinite(fc)) return NaN;
    var psm = fc / pu;
    if (psm <= 1.0 || !Number.isFinite(tmsVal) || tmsVal <= 0) return NaN;
    var alpha = Number.isFinite(curveExponent) ? curveExponent : 0.02;
    var denom = Math.pow(psm, alpha) - 1.0;
    if (denom <= 0) return NaN;
    return (curveConstant / denom) * tmsVal;
  }

  function classifyHierarchyLevel(voltageStr, feederName, explicitTier, config) {
    var tierMap = (config && config.explicitTierMap) || {
      "0. 132kV Source": 0,
      "1. 33kV Incoming": 1,
      "2a. 33kV Outgoing": 2,
      "2b. 33kV PTR Protection": 2,
      "3. 11kV Main PTR": 3,
      "4. 11kV Feeder": 4
    };
    var trimmed = explicitTier ? String(explicitTier).trim() : "";
    if (trimmed && Object.prototype.hasOwnProperty.call(tierMap, trimmed)) {
      return { tierNum: tierMap[trimmed], label: trimmed };
    }

    var v = parseVoltage(voltageStr);
    var fn = String(feederName || "").toLowerCase();
    var kw = (config && config.hierarchyKeywords) || {};
    var kw33Ptr = kw.hvPtr || ["ptr", "mva", "trafo", "transformer", "tx"];
    var kw33Out = kw.hvOutgoing || ["out", "outgoing", "tie"];
    var kw11Main = kw.lvMain || ["ptr", "main", "incomer", "inc", "mva", "lv", "trafo", "transformer"];

    if (v >= 100) return { tierNum: 0, label: "0. 132kV Source" };
    if (v >= 30) {
      if (kw33Ptr.some(function (k) { return fn.indexOf(k) !== -1; })) {
        return { tierNum: 2, label: "2b. 33kV PTR Protection" };
      }
      if (kw33Out.some(function (k) { return fn.indexOf(k) !== -1; })) {
        return { tierNum: 2, label: "2a. 33kV Outgoing" };
      }
      return { tierNum: 1, label: "1. 33kV Incoming" };
    }
    if (kw11Main.some(function (k) { return fn.indexOf(k) !== -1; })) {
      return { tierNum: 3, label: "3. 11kV Main PTR" };
    }
    return { tierNum: 4, label: "4. 11kV Feeder" };
  }

  function calculatePtrSc(vLlKv, ptrMva, ptrZPct) {
    var mva = toNum(ptrMva);
    var zPct = toNum(ptrZPct);
    if (Number.isFinite(mva) && mva > 0 && Number.isFinite(zPct) && zPct > 0) {
      var sqrt3 = Math.sqrt(3.0);
      var iFl = (mva * 1e6) / (sqrt3 * vLlKv * 1000.0);
      var iSc = iFl / (zPct / 100.0);
      return { iFlAmps: roundTo(iFl, 2), max3phScA: roundTo(iSc, 2) };
    }
    return { iFlAmps: null, max3phScA: null };
  }

  function calculatePtrNgrAndSc(vLlKv, ptrMva, ptrZPct, ngrOhms, ctPrimary, config) {
    var sqrt3 = Math.sqrt(3.0);
    var vLnVolts = (vLlKv * 1000.0) / sqrt3;
    var efRatio = Number((config && config.efPickupRatio) || 0.20);
    var sc = calculatePtrSc(vLlKv, ptrMva, ptrZPct);

    var ngr = toNum(ngrOhms);
    var ct = toNum(ctPrimary);
    var iEfMax = null;
    var recEfPickup = Number.isFinite(ct) ? ct * efRatio : null;
    var plugPct = efRatio * 100.0;

    if (Number.isFinite(ngr) && ngr > 0) {
      iEfMax = vLnVolts / ngr;
      recEfPickup = iEfMax * efRatio;
      if (Number.isFinite(ct) && ct > 0) {
        plugPct = (recEfPickup / ct) * 100.0;
      }
    }

    return {
      vLnVolts: roundTo(vLnVolts, 2),
      iFlAmps: sc.iFlAmps,
      max3phScA: sc.max3phScA,
      maxEfCurrentA: iEfMax !== null ? roundTo(iEfMax, 2) : null,
      recEfPickupA: recEfPickup !== null ? roundTo(recEfPickup, 2) : null,
      plugSettingPct: roundTo(plugPct, 2)
    };
  }

  function calculateHighSetLimit(upRow, downRow, faultType, marginSec, maxFc, config) {
    var ft = faultType || "OC";
    var margin = Number.isFinite(marginSec) ? marginSec : Number((config && config.defaultMarginSec) || 0.100);
    var maxFault = Number.isFinite(maxFc) ? maxFc : Number((config && config.maxFaultCurrentA) || 50000.0);

    var downV = parseVoltage(downRow.voltage);
    var upV = parseVoltage(upRow.voltage);
    var transRatio = downV / upV;

    var auditRules = (config && config.auditRules) || {};
    var ignore33kvPtrEf = auditRules.ignore33kvPtrEf !== false;
    var isolateEfByVoltage = auditRules.isolateEfByVoltage !== false;

    if (ft === "EF") {
      if (ignore33kvPtrEf && is33kvPtrRelay(downRow, config)) {
        return {
          finalLimitA: null,
          mathLimitA: null,
          ceilingLimitA: null,
          physicalCeilingA: null,
          transRatio: transRatio,
          message: "Ignored (33kV PTR Delta side — no EF grading vs 33kV In / MPPTCL)."
        };
      }
      if (isolateEfByVoltage && downV !== upV) {
        return {
          finalLimitA: null,
          mathLimitA: null,
          ceilingLimitA: null,
          physicalCeilingA: null,
          transRatio: transRatio,
          message: "Not Required (Delta-Star PTR isolates zero-sequence EF)."
        };
      }
    }

    var downCurve = getCurveParams(downRow.curve, config);
    var upCurve = getCurveParams(upRow.curve, config);

    var downPu = toNum(ft === "OC" ? downRow.ocPickupA : downRow.efPickupA);
    var downTms = toNum(ft === "OC" ? downRow.ocTms : downRow.efTms);
    var upPu = toNum(ft === "OC" ? upRow.ocPickupA : upRow.efPickupA);
    var upTms = toNum(ft === "OC" ? upRow.ocTms : upRow.efTms);

    if (!Number.isFinite(downPu) || !Number.isFinite(upPu) || !Number.isFinite(downTms) || !Number.isFinite(upTms)) {
      return {
        finalLimitA: null,
        mathLimitA: null,
        ceilingLimitA: null,
        physicalCeilingA: null,
        transRatio: transRatio,
        message: ft + " Pick-up or TMS missing."
      };
    }

    var physicalCeiling = null;
    if (ft === "OC") {
      var upSc = calculatePtrSc(upV, upRow.ptrMva, upRow.ptrZPct).max3phScA;
      var downSc = calculatePtrSc(downV, downRow.ptrMva, downRow.ptrZPct).max3phScA;
      var scCeils = [];
      if (downSc) scCeils.push(downSc);
      if (upSc) scCeils.push(upSc / transRatio);
      if (scCeils.length > 0) physicalCeiling = Math.min.apply(null, scCeils);
    }

    var searchUpper = physicalCeiling !== null ? Math.min(maxFault, physicalCeiling) : maxFault;

    function getMargin(iDown) {
      var iUp = iDown * transRatio;
      var tD = calcTime(iDown, downPu, downTms, downCurve.k, downCurve.alpha);
      var tU = calcTime(iUp, upPu, upTms, upCurve.k, upCurve.alpha);
      if (!Number.isFinite(tD) || !Number.isFinite(tU)) return NaN;
      return tU - tD;
    }

    var low = Math.max(downPu * 1.05, (upPu / transRatio) * 1.05);
    var high = searchUpper;
    var mathLimit = null;
    var msg = "";
    var marginMsInt = Math.round(margin * 1000);

    if (low >= high) {
      mathLimit = high;
      msg = ft + " bounded by fault ceiling (" + Math.round(high) + " A).";
    } else {
      var mLow = getMargin(low);
      var mHigh = getMargin(high);
      if (!Number.isFinite(mLow)) {
        msg = ft + " relays do not operate at low currents.";
      } else if (mLow < margin) {
        msg = ft + " grading fails at pick-up (" + Math.round(mLow * 1000) + "ms < " + marginMsInt + "ms).";
      } else if (mHigh > margin) {
        mathLimit = high;
        msg = ft + " selective up to " + Math.round(high) + " A.";
      } else {
        var mid = low;
        for (var i = 0; i < 100; i++) {
          mid = (low + high) / 2.0;
          var mMid = getMargin(mid);
          if (!Number.isFinite(mMid)) break;
          if (mMid > margin) low = mid;
          else high = mid;
          if (Math.abs(mMid - margin) < 0.001) break;
        }
        mathLimit = mid;
        msg = ft + " " + marginMsInt + "ms convergence at " + Math.round(mathLimit) + " A.";
      }
    }

    var upstreamInst = toNum(ft === "OC" ? upRow.ocInstA : upRow.efInstA);
    var ceilingLimit = Number.isFinite(upstreamInst) && upstreamInst > 0 ? upstreamInst / transRatio : null;

    var finalLimit = mathLimit;
    if (ceilingLimit !== null && (finalLimit === null || ceilingLimit < finalLimit)) {
      finalLimit = ceilingLimit;
      msg = ft + " capped by Upstream High-Set (" + Math.round(ceilingLimit) + " A).";
    }
    if (physicalCeiling !== null && (finalLimit === null || physicalCeiling < finalLimit)) {
      finalLimit = physicalCeiling;
      msg = "OC capped by PTR %Z SC limit (" + Math.round(physicalCeiling) + " A).";
    }

    return {
      finalLimitA: finalLimit,
      mathLimitA: mathLimit,
      ceilingLimitA: ceilingLimit,
      physicalCeilingA: physicalCeiling,
      transRatio: transRatio,
      message: msg
    };
  }

  function evaluateElementAudit(upRow, row, faultType, marginSec, ocLimitCap, config) {
    var ft = faultType || "OC";
    var downV = parseVoltage(row.voltage);
    var upV = parseVoltage(upRow.voltage);
    var auditRules = (config && config.auditRules) || {};
    var ignore33kvPtrEf = auditRules.ignore33kvPtrEf !== false;
    var isolateEfByVoltage = auditRules.isolateEfByVoltage !== false;

    if (ft === "EF" && ignore33kvPtrEf && is33kvPtrRelay(row, config)) {
      return {
        recHsLimitA: null,
        hsStatus: "N/A (33kV PTR Delta)",
        tmsStatus: "N/A (33kV PTR Delta)",
        note: "EF entry stored; grading ignored vs 33kV In / MPPTCL (Delta side)."
      };
    }
    if (ft === "EF" && isolateEfByVoltage && downV !== upV) {
      return {
        recHsLimitA: null,
        hsStatus: "N/A (Delta PTR)",
        tmsStatus: "N/A (Delta PTR)",
        note: "Isolated by 33/11kV Delta winding (no EF grading needed)."
      };
    }

    var margin = Number.isFinite(marginSec) ? marginSec : Number((config && config.defaultMarginSec) || 0.100);
    var marginMsInt = Math.round(margin * 1000);
    var hsTol = Number((config && config.hsToleranceMultiplier) || 1.005);
    var capEfByOc = auditRules.capEfByOcHs !== false;

    var currTms = toNum(ft === "OC" ? row.ocTms : row.efTms);
    var currInst = toNum(ft === "OC" ? row.ocInstA : row.efInstA);
    var upTms = toNum(ft === "OC" ? upRow.ocTms : upRow.efTms);

    if (!Number.isFinite(currTms) || currTms <= 0) {
      return {
        recHsLimitA: null,
        hsStatus: "FAIL",
        tmsStatus: "FAIL",
        note: "Missing/invalid " + ft + " TMS."
      };
    }

    var hs = calculateHighSetLimit(upRow, row, ft, margin, undefined, config);
    var finalLimit = hs.finalLimitA;
    var msg = hs.message;

    if (capEfByOc && ft === "EF" && finalLimit !== null && ocLimitCap !== null && ocLimitCap !== undefined && Number.isFinite(ocLimitCap) && finalLimit > ocLimitCap) {
      finalLimit = ocLimitCap;
      msg = "EF capped by OC HS limit (" + Math.round(ocLimitCap) + " A).";
    }

    var tmsFail = false;
    var notes = [];
    if (msg.toLowerCase().indexOf("fails at pick-up") !== -1) {
      tmsFail = true;
      notes.push(ft + " TMS margin < " + marginMsInt + "ms at pick-up.");
    } else if (Number.isFinite(upTms) && row.voltage === upRow.voltage && currTms >= upTms) {
      tmsFail = true;
      notes.push(ft + " TMS " + currTms.toFixed(4) + " >= upstream " + upTms.toFixed(4) + ".");
    } else if (finalLimit === null) {
      tmsFail = true;
      notes.push(msg);
    }

    var tmsStatus = tmsFail ? "FAIL" : "PASS";
    var hsStatus;

    if (!Number.isFinite(currInst) || currInst <= 0) {
      if (finalLimit !== null) {
        hsStatus = "PASS (No HS)";
        notes.push("Set " + ft + " HS <= " + Math.round(finalLimit) + "A if enabled.");
      } else {
        hsStatus = "FAIL";
        notes.push("No safe " + ft + " HS limit.");
      }
    } else {
      if (finalLimit === null) {
        hsStatus = "FAIL";
        notes.push("Existing " + ft + " HS " + Math.round(currInst) + "A unsafe (" + msg + ")");
      } else if (currInst <= finalLimit * hsTol) {
        hsStatus = "PASS (" + Math.round(currInst) + "A <= " + Math.round(finalLimit) + "A)";
      } else {
        hsStatus = "FAIL (" + Math.round(currInst) + "A > " + Math.round(finalLimit) + "A)";
        notes.push("Reduce " + ft + " HS from " + Math.round(currInst) + "A to <= " + Math.round(finalLimit) + "A.");
      }
    }

    return {
      recHsLimitA: finalLimit !== null ? roundTo(finalLimit, 1) : null,
      hsStatus: hsStatus,
      tmsStatus: tmsStatus,
      note: notes.length > 0 ? notes.join(" | ") : msg
    };
  }

  function resolveExternalUpstreamRow(ssUpstreamMap, ssName, allRelays, config) {
    var defaultLabel = (config && config.mpptclDefaultLabel) || "MPPTCL Default (33kV Source | 400/1A | OC 300A, EF 80A | 1.3s | TMS 0.1000)";
    var defaultRelay = (config && config.mpptclDefaultRelay) || {
      division: "MPPTCL",
      substation: "MPPTCL_132KV_SS",
      feeder: "33kV Source Incomer (MPPTCL)",
      voltage: "33 kV",
      ctA: 400.0,
      curve: "1.3 Sec curve",
      ocPickupA: 300.0,
      ocTms: 0.1000,
      ocInstA: null,
      efPickupA: 80.0,
      efTms: 0.1000,
      efInstA: null
    };
    var defaultRef = (config && config.mpptclSourceRef) || "MPPTCL 33kV Source (400/1A)";

    var choice = ssUpstreamMap && ssUpstreamMap[ssName];
    if (!choice || choice === defaultLabel) {
      return { row: defaultRelay, label: defaultRef };
    }

    var sepIdx = choice.indexOf(" | ");
    if (sepIdx !== -1) {
      var targetSs = choice.slice(0, sepIdx).trim().toUpperCase();
      var rest = choice.slice(sepIdx + 3);
      var lastParen = rest.lastIndexOf(" (");
      var targetFdr = (lastParen !== -1 ? rest.slice(0, lastParen) : rest).trim();
      for (var i = 0; i < allRelays.length; i++) {
        var r = allRelays[i];
        if (String(r.substation || "").trim().toUpperCase() === targetSs &&
            String(r.feeder || "").trim() === targetFdr) {
          return {
            row: r,
            label: r.substation + " - " + r.feeder + " (" + r.voltage + ")"
          };
        }
      }
    }

    return { row: defaultRelay, label: defaultRef };
  }

  function runHierarchicalAudit(records, ssUpstreamMap, marginSec, config) {
    if (!records || records.length === 0) return [];
    var margin = Number.isFinite(marginSec) ? marginSec : Number((config && config.defaultMarginSec) || 0.100);

    var initialized = records.map(function (raw) {
      var cls = classifyHierarchyLevel(raw.voltage, raw.feeder, raw.hierarchy, config);
      return {
        tierNum: cls.tierNum,
        record: Object.assign({}, raw, {
          hierarchy: cls.label,
          parentRelay: String(raw.parentRelay || "").trim(),
          upstreamRef: "Root / Source",
          ocHsCheck100ms: "N/A",
          recOcHsLimitA: null,
          ocTmsCheck: "PASS",
          efHsCheck100ms: "N/A",
          recEfHsLimitA: null,
          efTmsCheck: "PASS",
          auditNote: "Top-level relay."
        })
      };
    });

    initialized.sort(function (a, b) {
      if (a.record.substation < b.record.substation) return -1;
      if (a.record.substation > b.record.substation) return 1;
      if (a.tierNum !== b.tierNum) return a.tierNum - b.tierNum;
      if (a.record.feeder < b.record.feeder) return -1;
      if (a.record.feeder > b.record.feeder) return 1;
      return 0;
    });

    var allSorted = initialized.map(function (x) { return x.record; });
    var groupsMap = {};
    var groupOrder = [];
    initialized.forEach(function (item) {
      var ss = item.record.substation;
      if (!groupsMap[ss]) {
        groupsMap[ss] = [];
        groupOrder.push(ss);
      }
      groupsMap[ss].push(item);
    });

    var result = [];
    groupOrder.forEach(function (ssName) {
      var grp = groupsMap[ssName];
      grp.forEach(function (tiered) {
        var row = Object.assign({}, tiered.record);
        var currTier = tiered.tierNum;
        var parentName = String(row.parentRelay || "").trim();
        var upRow = null;
        var upLabel = "";

        if (parentName && parentName !== "Root / Source") {
          for (var i = 0; i < grp.length; i++) {
            if (String(grp[i].record.feeder || "").trim() === parentName) {
              upRow = grp[i].record;
              upLabel = upRow.feeder + " (" + upRow.voltage + ")";
              break;
            }
          }
        }

        if (!upRow) {
          var candidates = grp.filter(function (g) { return g.tierNum < currTier; });
          if (candidates.length > 0) {
            var maxTier = Math.max.apply(null, candidates.map(function (c) { return c.tierNum; }));
            for (var j = 0; j < candidates.length; j++) {
              if (candidates[j].tierNum === maxTier) {
                upRow = candidates[j].record;
                upLabel = upRow.feeder + " (" + upRow.voltage + ")";
                break;
              }
            }
          }
        }

        if (!upRow) {
          if (String(row.division || "").trim().toUpperCase() === "MPPTCL") {
            row.upstreamRef = "MPPTCL Grid Source";
            row.ocHsCheck100ms = "SOURCE";
            row.efHsCheck100ms = "SOURCE";
            row.auditNote = "MPPTCL reference source relay (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000).";
            result.push(row);
            return;
          }
          var ext = resolveExternalUpstreamRow(ssUpstreamMap, ssName, allSorted, config);
          upRow = ext.row;
          upLabel = ext.label;
        }

        var ocAudit = evaluateElementAudit(upRow, row, "OC", margin, null, config);
        var efAudit = evaluateElementAudit(upRow, row, "EF", margin, ocAudit.recHsLimitA, config);

        row.upstreamRef = upLabel;
        row.recOcHsLimitA = ocAudit.recHsLimitA;
        row.ocHsCheck100ms = ocAudit.hsStatus;
        row.ocTmsCheck = ocAudit.tmsStatus;
        row.recEfHsLimitA = efAudit.recHsLimitA;
        row.efHsCheck100ms = efAudit.hsStatus;
        row.efTmsCheck = efAudit.tmsStatus;
        row.auditNote = "[OC] " + ocAudit.note + " || [EF] " + efAudit.note;
        result.push(row);
      });
    });

    return result;
  }

  function evaluateTccPlot(relays, baseVoltageKv, faultType, sampleCurrents, showMpptcl, config) {
    var ft = faultType || "OC";
    var baseV = Number(baseVoltageKv) || 33.0;
    var instDropTime = Number((config && config.instDropTimeSec) || 0.03);
    var maxChartI = sampleCurrents && sampleCurrents.length > 0 ? sampleCurrents[sampleCurrents.length - 1] : 25000.0;

    function buildCurve(row, isMpptcl) {
      var rowV = parseVoltage(row.voltage);
      if (!isMpptcl && ft === "EF" && (rowV !== baseV || is33kvPtrRelay(row, config))) {
        return null;
      }

      var cp = getCurveParams(row.curve, config);
      var pu = toNum(ft === "OC" ? row.ocPickupA : row.efPickupA);
      var tms = toNum(ft === "OC" ? row.ocTms : row.efTms);
      var inst = toNum(ft === "OC" ? row.ocInstA : row.efInstA);

      if (!Number.isFinite(pu) || !Number.isFinite(tms) || pu <= 0 || tms <= 0) {
        return null;
      }

      var maxPhysBase = null;
      if (!isMpptcl && ft === "OC") {
        var scMax = calculatePtrSc(rowV, row.ptrMva, row.ptrZPct).max3phScA;
        if (scMax) maxPhysBase = scMax * (rowV / baseV);
      }
      var instBase = Number.isFinite(inst) && inst > 0 ? inst * (rowV / baseV) : null;

      var points = [];
      for (var i = 0; i < sampleCurrents.length; i++) {
        var fcBase = sampleCurrents[i];
        if (!isMpptcl && maxPhysBase !== null && fcBase > maxPhysBase) continue;
        if (!isMpptcl && instBase !== null && fcBase > instBase) continue;
        var tIdmt = calcTime(fcBase * (baseV / rowV), pu, tms, cp.k, cp.alpha);
        if (Number.isFinite(tIdmt)) {
          points.push([fcBase, tIdmt]);
        }
      }

      if (!isMpptcl) {
        var upperBound = maxPhysBase !== null ? maxPhysBase : maxChartI;
        if (instBase !== null && instBase <= upperBound) {
          var tAtInst = calcTime(instBase * (baseV / rowV), pu, tms, cp.k, cp.alpha);
          if (Number.isFinite(tAtInst)) {
            points.push([instBase, tAtInst]);
            points.push([instBase, instDropTime]);
            points.push([upperBound, instDropTime]);
          }
        }
      }

      return {
        id: row.id !== undefined ? row.id : -1,
        isDashed: !!isMpptcl,
        maxPhysBase: maxPhysBase,
        points: points
      };
    }

    var curves = [];
    if (showMpptcl && (ft === "OC" || baseV >= 30)) {
      var mRow = (config && config.mpptclDefaultRelay) || {
        id: -1,
        voltage: "33 kV",
        curve: "1.3 Sec curve",
        ocPickupA: 300.0,
        ocTms: 0.1000,
        efPickupA: 80.0,
        efTms: 0.1000
      };
      var mCurve = buildCurve(mRow, true);
      if (mCurve) curves.push(mCurve);
    }

    for (var idx = 0; idx < (relays || []).length; idx++) {
      var c = buildCurve(relays[idx], false);
      if (c) curves.push(c);
    }
    return curves;
  }

  var api = {
    engineVersion: "1.3.1",
    calcTime: calcTime,
    is33kvPtrRelay: is33kvPtrRelay,
    classifyHierarchyLevel: classifyHierarchyLevel,
    calculatePtrSc: calculatePtrSc,
    calculatePtrNgrAndSc: calculatePtrNgrAndSc,
    calculateHighSetLimit: calculateHighSetLimit,
    evaluateElementAudit: evaluateElementAudit,
    runHierarchicalAudit: runHierarchicalAudit,
    evaluateTccPlot: evaluateTccPlot,
    dispatch: function (action, payload) {
      var cfg = (payload && payload.config) || {};
      switch (action) {
        case "audit":
          return runHierarchicalAudit(payload.records || [], payload.ssUpstreamMap || {}, payload.marginSec, cfg);
        case "highSet":
          return calculateHighSetLimit(payload.upRow, payload.downRow, payload.faultType, payload.marginSec, payload.maxFc, cfg);
        case "ptrStats":
          return calculatePtrNgrAndSc(payload.vLlKv, payload.ptrMva, payload.ptrZPct, payload.ptrNgrOhms, payload.ctPrimary, cfg);
        case "tccPlot":
          return evaluateTccPlot(payload.relays, payload.baseVoltageKv, payload.faultType, payload.sampleCurrents, payload.showMpptcl, cfg);
        case "ping":
          return { ok: true, engineVersion: api.engineVersion };
        default:
          throw new Error("Unknown OTA action: " + action);
      }
    }
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = api;
  }
  globalScope.RelayOtaEngine = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
