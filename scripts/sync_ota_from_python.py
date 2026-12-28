#!/usr/bin/env python3
"""
Extracts live constants, MPPTCL defaults, hierarchy tiers, curves, and sheet URL
from `relay_app.py` via Python AST (without needing Streamlit/pandas installed),
updates `ota/relay_config.json`, refreshes `ota/manifest.json` with SHA-256
checksums & incremented `bundleVersion` when content changes, and copies the
bundle into `android/app/src/main/assets/ota/`.
"""

import ast
import hashlib
import json
import os
import shutil
import subprocess
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RELAY_APP_PATH = os.path.join(ROOT, "relay_app.py")
OTA_DIR = os.path.join(ROOT, "ota")
CONFIG_PATH = os.path.join(OTA_DIR, "relay_config.json")
ENGINE_PATH = os.path.join(OTA_DIR, "relay_engine.js")
MANIFEST_PATH = os.path.join(OTA_DIR, "manifest.json")
ANDROID_ASSETS_OTA_DIR = os.path.join(
    ROOT, "android", "app", "src", "main", "assets", "ota"
)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def safe_eval_ast(node):
    """Evaluates literal AST nodes, substituting np.nan with None."""
    if isinstance(node, ast.Attribute):
        if isinstance(node.value, ast.Name) and node.value.id == "np" and node.attr == "nan":
            return None
    if isinstance(node, ast.Dict):
        return {safe_eval_ast(k): safe_eval_ast(v) for k, v in zip(node.keys, node.values)}
    if isinstance(node, ast.List):
        return [safe_eval_ast(e) for e in node.elts]
    if isinstance(node, ast.Tuple):
        return [safe_eval_ast(e) for e in node.elts]
    return ast.literal_eval(node)


def extract_from_relay_app(path: str) -> dict:
    with open(path, "r", encoding="utf-8") as f:
        source = f.read()

    tree = ast.parse(source, filename=path)
    extracted = {}

    target_vars = {
        "GSHEET_URL",
        "CURVE_CONSTANTS",
        "MPPTCL_DEFAULT_LABEL",
        "MPPTCL_DEFAULT_RELAY",
        "BASE_COLUMNS",
        "AUDIT_COLUMNS",
        "ROLE_OPTIONS",
        "ROLE_VOLTAGE_DEFAULT",
    }

    for node in ast.walk(tree):
        if isinstance(node, ast.Assign):
            for tgt in node.targets:
                if isinstance(tgt, ast.Name) and tgt.id in target_vars:
                    try:
                        extracted[tgt.id] = safe_eval_ast(node.value)
                    except Exception:
                        pass
        elif isinstance(node, ast.FunctionDef):
            if node.name == "run_hierarchical_audit":
                for arg, default in zip(
                    reversed(node.args.args), reversed(node.args.defaults)
                ):
                    if arg.arg == "margin_sec":
                        extracted["default_margin_sec"] = float(safe_eval_ast(default))
            elif node.name == "calculate_high_set_limit":
                for arg, default in zip(
                    reversed(node.args.args), reversed(node.args.defaults)
                ):
                    if arg.arg == "max_fc":
                        extracted["max_fc"] = float(safe_eval_ast(default))
                    elif arg.arg == "margin":
                        extracted["hs_margin_sec"] = float(safe_eval_ast(default))

    extracted["has_33kv_ptr_ef_ignore"] = "is_33kv_ptr_relay" in source
    extracted["has_dyn11_isolation"] = "down_v != up_v" in source

    return extracted


def git_head_short() -> str:
    try:
        out = subprocess.check_output(
            ["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True
        ).strip()
        return out
    except Exception:
        return "local"


def build_relay_config(ext: dict) -> dict:
    mpptcl_raw = ext.get("MPPTCL_DEFAULT_RELAY", {})
    mpptcl_camel = {
        "id": -1,
        "division": mpptcl_raw.get("Division", "MPPTCL"),
        "substation": mpptcl_raw.get("Substation", "MPPTCL_132KV_SS"),
        "feeder": mpptcl_raw.get("Feeder", "33kV Source Incomer (MPPTCL)"),
        "voltage": mpptcl_raw.get("Voltage", "33 kV"),
        "ctA": mpptcl_raw.get("CT (A)", 400.0),
        "curve": mpptcl_raw.get("Curve", "1.3 Sec curve"),
        "ptrMva": mpptcl_raw.get("PTR MVA"),
        "ptrZPct": mpptcl_raw.get("PTR %Z"),
        "ptrNgrOhms": None,
        "maxNgrEfA": None,
        "ocPickupA": mpptcl_raw.get("OC Pick-up (A)", 300.0),
        "ocTms": mpptcl_raw.get("OC TMS", 0.1000),
        "ocInstA": mpptcl_raw.get("OC Inst (A)"),
        "efPickupA": mpptcl_raw.get("EF Pick-up (A)", 80.0),
        "efTms": mpptcl_raw.get("EF TMS", 0.1000),
        "efInstA": mpptcl_raw.get("EF Inst (A)"),
        "hierarchy": mpptcl_raw.get("Hierarchy", "0. 132kV Source"),
        "parentRelay": mpptcl_raw.get("Parent Relay", "Root / Source"),
        "upstreamRef": "MPPTCL Grid Source",
        "ocHsCheck100ms": "SOURCE",
        "ocTmsCheck": "PASS",
        "efHsCheck100ms": "SOURCE",
        "efTmsCheck": "PASS",
        "auditNote": (
            f"MPPTCL reference source relay ({int(mpptcl_raw.get('CT (A)', 400))}/1A, "
            f"OC {int(mpptcl_raw.get('OC Pick-up (A)', 300))}A, "
            f"EF {int(mpptcl_raw.get('EF Pick-up (A)', 80))}A, "
            f"TMS {float(mpptcl_raw.get('OC TMS', 0.1)):.4f})."
        ),
    }

    role_options = ext.get(
        "ROLE_OPTIONS",
        [
            "1. 33kV Incoming",
            "2a. 33kV Outgoing",
            "2b. 33kV PTR Protection",
            "3. 11kV Main PTR",
            "4. 11kV Feeder",
        ],
    )

    return {
        "schemaVersion": 1,
        "gsheetUrl": ext.get(
            "GSHEET_URL",
            "https://docs.google.com/spreadsheets/d/1jzdbWPRC-zKd7qeQ9d5_eimUjqwYd5LbtCtTxmuhmOQ/edit?usp=sharing",
        ),
        "defaultMarginSec": ext.get("default_margin_sec", 0.100),
        "maxFaultCurrentA": ext.get("max_fc", 50000.0),
        "instDropTimeSec": 0.03,
        "hsToleranceMultiplier": 1.005,
        "efPickupRatio": 0.20,
        "defaultPlotBaseVoltage": "33 kV",
        "defaultCurveExponent": 0.02,
        "curveConstants": ext.get(
            "CURVE_CONSTANTS",
            {"1.3 Sec curve": 0.0607, "3.0 Sec curve": 0.14},
        ),
        "curveExponents": {},
        "mpptclDefaultLabel": ext.get(
            "MPPTCL_DEFAULT_LABEL",
            "MPPTCL Default (33kV Source | 400/1A | OC 300A, EF 80A | 1.3s | TMS 0.1000)",
        ),
        "mpptclSourceRef": "MPPTCL 33kV Source (400/1A)",
        "mpptclDefaultRelay": mpptcl_camel,
        "roleOptions": role_options,
        "allHierarchyOptions": ["0. 132kV Source"] + role_options,
        "roleVoltageDefault": {
            "0. 132kV Source": "132 kV",
            **ext.get(
                "ROLE_VOLTAGE_DEFAULT",
                {
                    "1. 33kV Incoming": "33 kV",
                    "2a. 33kV Outgoing": "33 kV",
                    "2b. 33kV PTR Protection": "33 kV",
                    "3. 11kV Main PTR": "11 kV",
                    "4. 11kV Feeder": "11 kV",
                },
            ),
        },
        "explicitTierMap": {
            "0. 132kV Source": 0,
            "1. 33kV Incoming": 1,
            "2a. 33kV Outgoing": 2,
            "2b. 33kV PTR Protection": 2,
            "3. 11kV Main PTR": 3,
            "4. 11kV Feeder": 4,
        },
        "hierarchyKeywords": {
            "hvPtr": ["ptr", "mva", "trafo", "transformer", "tx"],
            "hvOutgoing": ["out", "outgoing", "tie"],
            "lvMain": ["ptr", "main", "incomer", "inc", "mva", "lv", "trafo", "transformer"],
        },
        "auditRules": {
            "capEfByOcHs": True,
            "sameVoltageTmsCheck": True,
            "ignore33kvPtrEf": bool(ext.get("has_33kv_ptr_ef_ignore", True)),
            "isolateEfByVoltage": bool(ext.get("has_dyn11_isolation", True)),
        },
        "baseColumns": ext.get("BASE_COLUMNS", []),
        "auditColumns": ext.get("AUDIT_COLUMNS", []),
    }


def main():
    os.makedirs(OTA_DIR, exist_ok=True)
    os.makedirs(ANDROID_ASSETS_OTA_DIR, exist_ok=True)

    ext = extract_from_relay_app(RELAY_APP_PATH)
    new_cfg = build_relay_config(ext)
    new_cfg_json = json.dumps(new_cfg, indent=2, ensure_ascii=False) + "\n"

    old_cfg_json = None
    if os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "r", encoding="utf-8") as f:
            old_cfg_json = f.read()

    if old_cfg_json != new_cfg_json:
        with open(CONFIG_PATH, "w", encoding="utf-8") as f:
            f.write(new_cfg_json)
        print("Updated ota/relay_config.json from relay_app.py")
    else:
        print("ota/relay_config.json is already up to date")

    cfg_sha = sha256_file(CONFIG_PATH)
    eng_sha = sha256_file(ENGINE_PATH)

    prev_manifest = {}
    if os.path.exists(MANIFEST_PATH):
        with open(MANIFEST_PATH, "r", encoding="utf-8") as f:
            prev_manifest = json.load(f)

    prev_version = int(prev_manifest.get("bundleVersion", 0))
    changed = (
        prev_manifest.get("configSha256") != cfg_sha
        or prev_manifest.get("engineSha256") != eng_sha
        or prev_version == 0
    )

    if changed:
        manifest = {
            "schemaVersion": 1,
            "bundleVersion": prev_version + 1,
            "updatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "sourceCommit": git_head_short(),
            "configFile": "relay_config.json",
            "configSha256": cfg_sha,
            "engineFile": "relay_engine.js",
            "engineSha256": eng_sha,
        }
        with open(MANIFEST_PATH, "w", encoding="utf-8") as f:
            json.dump(manifest, f, indent=2)
            f.write("\n")
        print(f"Published OTA manifest bundleVersion={manifest['bundleVersion']}")
    else:
        print(f"No OTA payload changes; keeping bundleVersion={prev_version}")

    # Mirror OTA bundle into Android assets so fresh APK/AAB always seeds the latest OTA
    for name in ("manifest.json", "relay_config.json", "relay_engine.js"):
        shutil.copy2(os.path.join(OTA_DIR, name), os.path.join(ANDROID_ASSETS_OTA_DIR, name))
    print("Synced ota/ bundle into android/app/src/main/assets/ota/")


if __name__ == "__main__":
    main()
