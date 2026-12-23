import streamlit as st
import numpy as np
import pandas as pd
import plotly.graph_objects as go
import os
import re
import math
from datetime import datetime
import gspread
from google.oauth2.service_account import Credentials

# --- APP SETUP ---
st.set_page_config(page_title="DISCOM Relay Coordination", layout="wide")

st.title("⚡ Protection Relay Time Grading (OC & EF)")
st.markdown("""
**Hierarchical Constraint Mode (MPPTCL Source → 33kV In → 33kV Outgoing / 33kV PTR → 11kV Main PTR → 11kV Feeders):** 
Enforces the "Hard Ceiling Rule" for **both Phase Overcurrent (OC) and Earth Fault (EF)** with **MPPTCL 132/33 kV Parent Substation** defaults (`400/1A CT`, `OC 75% = 300A`, `EF 20% = 80A`, `1.3 Sec`, `TMS 0.1000`), PTR `%Z` 3-phase fault ceilings, and PTR Neutral Earth Resistance ($R_{\\text{NGR}}$) ceilings.
""")

# --- MPPTCL DEFAULT SOURCE RELAY CONSTANTS ---
MPPTCL_DEFAULT_LABEL = "MPPTCL Default (33kV Source | 400/1A | OC 300A, EF 80A | 1.3s | TMS 0.1000)"
MPPTCL_DEFAULT_RELAY = {
    "Division": "MPPTCL",
    "Substation": "MPPTCL_132KV_SS",
    "Feeder": "33kV Source Incomer (MPPTCL)",
    "Voltage": "33 kV",
    "CT (A)": 400.0,
    "Curve": "1.3 Sec curve",
    "PTR MVA": np.nan,
    "PTR %Z": np.nan,
    "PTR NGR (Ohms)": np.nan,
    "Max NGR EF (A)": np.nan,
    "OC Pick-up (A)": 300.0,   # 75% of 400A
    "OC TMS": 0.1000,
    "OC Inst (A)": np.nan,
    "EF Pick-up (A)": 80.0,    # 20% of 400A
    "EF TMS": 0.1000,
    "EF Inst (A)": np.nan,
    "Hierarchy": "0. 132kV Source",
    "Parent Relay": "Root / Source",
}

# --- DATABASE & GOOGLE SHEETS LOGIC ---
DATA_FILE = "discom_relay_database.csv"
GSHEET_URL = "https://docs.google.com/spreadsheets/d/1jzdbWPRC-zKd7qeQ9d5_eimUjqwYd5LbtCtTxmuhmOQ/edit?usp=sharing"
SERVICE_ACCOUNT_FILE = "service_account.json"

BASE_COLUMNS = [
    "Division", "Substation", "Feeder", "Voltage", "CT (A)", "Curve",
    "PTR MVA", "PTR %Z", "PTR NGR (Ohms)", "Max NGR EF (A)",
    "OC Pick-up (A)", "OC TMS", "OC Inst (A)", 
    "EF Pick-up (A)", "EF TMS", "EF Inst (A)"
]

AUDIT_COLUMNS = [
    "Hierarchy", "Parent Relay", "Upstream Ref",
    "100ms OC HS Check", "Rec. OC HS <= (A)", "OC TMS Check",
    "100ms EF HS Check", "Rec. EF HS <= (A)", "EF TMS Check",
    "Audit Note"
]

COLUMNS = BASE_COLUMNS + AUDIT_COLUMNS

FLOAT_COLUMNS = [
    "CT (A)", "PTR MVA", "PTR %Z", "PTR NGR (Ohms)", "Max NGR EF (A)",
    "OC Pick-up (A)", "OC TMS", "OC Inst (A)", 
    "EF Pick-up (A)", "EF TMS", "EF Inst (A)",
    "Rec. OC HS <= (A)", "Rec. EF HS <= (A)"
]

TEXT_COLUMNS = [c for c in COLUMNS if c not in FLOAT_COLUMNS]

def enforce_float_dtypes(df):
    """Ensures numeric columns are float64 and text/audit columns are object (prevents LossySetitemError)."""
    for col in COLUMNS:
        if col not in df.columns:
            df[col] = np.nan if col in FLOAT_COLUMNS else ""
    for f_col in FLOAT_COLUMNS:
        df[f_col] = pd.to_numeric(df[f_col], errors="coerce").astype("float64")
    for t_col in TEXT_COLUMNS:
        df[t_col] = df[t_col].fillna("").astype(str).astype(object)
    return df[COLUMNS]

def load_db():
    if os.path.exists(DATA_FILE):
        df = pd.read_csv(DATA_FILE)
        return enforce_float_dtypes(df)
    return enforce_float_dtypes(pd.DataFrame(columns=COLUMNS))

def save_db(dataframe):
    clean_df = enforce_float_dtypes(dataframe.copy())
    clean_df.to_csv(DATA_FILE, index=False)

def get_gspread_client():
    scopes = [
        "https://www.googleapis.com/auth/spreadsheets",
        "https://www.googleapis.com/auth/drive"
    ]
    if "gcp_service_account" in st.secrets:
        creds = Credentials.from_service_account_info(
            st.secrets["gcp_service_account"], scopes=scopes
        )
        return gspread.authorize(creds)
    elif os.path.exists(SERVICE_ACCOUNT_FILE):
        creds = Credentials.from_service_account_file(
            SERVICE_ACCOUNT_FILE, scopes=scopes
        )
        return gspread.authorize(creds)
    else:
        raise FileNotFoundError(
            "Google credentials not found. Add `service_account.json` to your project directory "
            "or configure `[gcp_service_account]` in `.streamlit/secrets.toml`."
        )

def clean_numeric_field(val):
    if val is None or pd.isna(val):
        return None
    s = str(val).strip()
    if not s or "no relay" in s.lower() or s.lower() in ("nan", "none", "na", "n/a", "-"):
        return None
    s = re.sub(r'(?i)\bO\b', '0', s)
    s = re.sub(r'(?i)O(?=\.)', '0', s)
    s = re.sub(r'(?i)(?<=\.)O', '0', s)
    s = s.replace("%", "").strip()
    m = re.search(r"-?\d+(?:\.\d+)?", s)
    return float(m.group(0)) if m else None

def parse_ct_primary(ct_str):
    if not ct_str:
        return None
    s = str(ct_str).strip()
    if "/" in s:
        s = s.split("/")[0]
    return clean_numeric_field(s)

def normalize_voltage_label(v_str):
    s = str(v_str).lower()
    if "132" in s:
        return "132 kV"
    elif "33" in s:
        return "33 kV"
    return "11 kV"

def normalize_curve_label(c_str):
    s = str(c_str).strip().lower()
    if "1.3" in s or "1,3" in s:
        return "1.3 Sec curve"
    elif "3.0" in s or re.search(r"\b3\b", s):
        return "3.0 Sec curve"
    return "1.3 Sec curve"

# --- CORE MATH & HIERARCHY LOGIC ---
CURVE_CONSTANTS = {
    "1.3 Sec curve": 0.0607,
    "3.0 Sec curve": 0.14
}

def calc_time(fault_current, pickup_current, tms, curve_constant):
    if not pickup_current or pickup_current == 0 or pd.isna(pickup_current):
        return np.nan
    psm = fault_current / pickup_current
    if psm <= 1.0 or not tms or pd.isna(tms):
        return np.nan
    return (curve_constant / ((psm ** 0.02) - 1)) * tms

def parse_voltage(v_str):
    try:
        return float(str(v_str).lower().replace("kv", "").strip())
    except Exception:
        return 11.0

def classify_hierarchy_level(voltage_str, feeder_name, explicit_tier=None):
    if explicit_tier and str(explicit_tier).strip():
        tier_map = {
            "0. 132kV Source": 0,
            "1. 33kV Incoming": 1,
            "2a. 33kV Outgoing": 2,
            "2b. 33kV PTR Protection": 2,
            "3. 11kV Main PTR": 3,
            "4. 11kV Feeder": 4,
        }
        if explicit_tier in tier_map:
            return tier_map[explicit_tier], explicit_tier

    v = parse_voltage(voltage_str)
    fn = str(feeder_name).lower()

    if v >= 100:
        return 0, "0. 132kV Source"
    elif v >= 30:
        if any(k in fn for k in ["ptr", "mva", "trafo", "transformer", "tx"]):
            return 2, "2b. 33kV PTR Protection"
        if any(k in fn for k in ["out", "outgoing", "tie"]):
            return 2, "2a. 33kV Outgoing"
        return 1, "1. 33kV Incoming"
    else:
        if any(k in fn for k in ["ptr", "main", "incomer", "inc", "mva", "lv", "trafo", "transformer"]):
            return 3, "3. 11kV Main PTR"
        return 4, "4. 11kV Feeder"

def calculate_ptr_ngr_and_sc(v_ll_kv, ptr_mva, ptr_z_pct, ngr_ohms, ct_primary):
    v_ln_volts = (v_ll_kv * 1000.0) / math.sqrt(3)
    i_fl_amps = None
    i_sc_max_3ph = None
    if ptr_mva and pd.notna(ptr_mva) and float(ptr_mva) > 0 and ptr_z_pct and pd.notna(ptr_z_pct) and float(ptr_z_pct) > 0:
        i_fl_amps = (float(ptr_mva) * 1e6) / (math.sqrt(3) * v_ll_kv * 1000.0)
        i_sc_max_3ph = i_fl_amps / (float(ptr_z_pct) / 100.0)

    i_ef_max = None
    rec_ef_pickup = (float(ct_primary) * 0.20) if (ct_primary and pd.notna(ct_primary)) else None
    plug_pct = 20.0

    if ngr_ohms and pd.notna(ngr_ohms) and float(ngr_ohms) > 0:
        i_ef_max = v_ln_volts / float(ngr_ohms)
        rec_ef_pickup = i_ef_max * 0.20
        if ct_primary and pd.notna(ct_primary) and float(ct_primary) > 0:
            plug_pct = (rec_ef_pickup / float(ct_primary)) * 100.0

    return {
        "v_ln_volts": round(v_ln_volts, 2),
        "i_fl_amps": round(i_fl_amps, 2) if i_fl_amps else None,
        "max_3ph_sc_A": round(i_sc_max_3ph, 2) if i_sc_max_3ph else None,
        "max_ef_current_A": round(i_ef_max, 2) if i_ef_max else None,
        "rec_ef_pickup_A": round(rec_ef_pickup, 2) if rec_ef_pickup else None,
        "plug_setting_pct": round(plug_pct, 2)
    }

def calculate_high_set_limit(up_row, down_row, fault_type="OC", margin=0.100, max_fc=50000):
    down_v = parse_voltage(down_row["Voltage"])
    up_v = parse_voltage(up_row["Voltage"])
    trans_ratio = down_v / up_v 
    
    c_down = CURVE_CONSTANTS.get(down_row["Curve"], 0.0607)
    c_up = CURVE_CONSTANTS.get(up_row["Curve"], 0.0607)
    
    down_pu = pd.to_numeric(down_row.get(f"{fault_type} Pick-up (A)"), errors="coerce")
    down_tms = pd.to_numeric(down_row.get(f"{fault_type} TMS"), errors="coerce")
    up_pu = pd.to_numeric(up_row.get(f"{fault_type} Pick-up (A)"), errors="coerce")
    up_tms = pd.to_numeric(up_row.get(f"{fault_type} TMS"), errors="coerce")

    if pd.isna(down_pu) or pd.isna(up_pu) or pd.isna(down_tms) or pd.isna(up_tms):
        return None, None, None, None, trans_ratio, f"{fault_type} Pick-up or TMS missing."

    up_ptr_stats = calculate_ptr_ngr_and_sc(
        up_v, up_row.get("PTR MVA"), up_row.get("PTR %Z"), up_row.get("PTR NGR (Ohms)"), up_row.get("CT (A)")
    )
    down_ptr_stats = calculate_ptr_ngr_and_sc(
        down_v, down_row.get("PTR MVA"), down_row.get("PTR %Z"), down_row.get("PTR NGR (Ohms)"), down_row.get("CT (A)")
    )

    physical_ceiling = None
    if fault_type == "EF":
        ngr_ceilings = []
        if down_ptr_stats["max_ef_current_A"]:
            ngr_ceilings.append(down_ptr_stats["max_ef_current_A"])
        if up_ptr_stats["max_ef_current_A"]:
            ngr_ceilings.append(up_ptr_stats["max_ef_current_A"] / trans_ratio)
        if ngr_ceilings:
            physical_ceiling = min(ngr_ceilings)
    elif fault_type == "OC":
        sc_ceilings = []
        if down_ptr_stats["max_3ph_sc_A"]:
            sc_ceilings.append(down_ptr_stats["max_3ph_sc_A"])
        if up_ptr_stats["max_3ph_sc_A"]:
            sc_ceilings.append(up_ptr_stats["max_3ph_sc_A"] / trans_ratio)
        if sc_ceilings:
            physical_ceiling = min(sc_ceilings)

    search_upper = min(float(max_fc), physical_ceiling) if physical_ceiling else float(max_fc)

    def get_margin(I_down):
        I_up = I_down * trans_ratio
        t_d = calc_time(I_down, down_pu, down_tms, c_down)
        t_u = calc_time(I_up, up_pu, up_tms, c_up)
        if np.isnan(t_d) or np.isnan(t_u):
            return np.nan
        return t_u - t_d

    min_i_down = down_pu * 1.05
    min_i_up_referred = (up_pu / trans_ratio) * 1.05
    low = max(min_i_down, min_i_up_referred)
    high = search_upper
    math_limit = None
    msg = ""

    if low >= high:
        math_limit = high
        msg = f"{fault_type} bounded by fault ceiling ({high:.0f} A)."
    else:
        m_low = get_margin(low)
        m_high = get_margin(high)

        if np.isnan(m_low):
            msg = f"{fault_type} relays do not operate at low currents."
        elif m_low < margin:
            msg = f"{fault_type} grading fails at pick-up ({m_low*1000:.0f}ms < 100ms)."
        elif m_high > margin:
            math_limit = high
            msg = f"{fault_type} selective up to {high:.0f} A."
        else:
            mid = low
            for _ in range(100):
                mid = (low + high) / 2.0
                m_mid = get_margin(mid)
                if np.isnan(m_mid):
                    break
                if m_mid > margin:
                    low = mid
                else:
                    high = mid
                if abs(m_mid - margin) < 0.001:
                    break
            math_limit = mid
            msg = f"{fault_type} 100ms convergence at {math_limit:.0f} A."

    upstream_inst = pd.to_numeric(up_row.get(f"{fault_type} Inst (A)"), errors="coerce")
    ceiling_limit = None
    if pd.notna(upstream_inst) and float(upstream_inst) > 0:
        ceiling_limit = float(upstream_inst) / trans_ratio

    final_limit = math_limit
    if ceiling_limit is not None and (final_limit is None or ceiling_limit < final_limit):
        final_limit = ceiling_limit
        msg = f"{fault_type} capped by Upstream High-Set ({ceiling_limit:.0f} A)."
    if physical_ceiling is not None and (final_limit is None or physical_ceiling < final_limit):
        final_limit = physical_ceiling
        msg = f"{fault_type} capped by PTR {'NGR EF' if fault_type == 'EF' else '%Z SC'} limit ({physical_ceiling:.0f} A)."

    return final_limit, math_limit, ceiling_limit, physical_ceiling, trans_ratio, msg

def resolve_external_upstream_row(ss_upstream_map, ss_name, full_df):
    """Returns the selected upstream source row (MPPTCL Default or another substation's 33kV relay)."""
    choice = ss_upstream_map.get(ss_name, MPPTCL_DEFAULT_LABEL)
    if choice == MPPTCL_DEFAULT_LABEL or not choice:
        return pd.Series(MPPTCL_DEFAULT_RELAY), "MPPTCL 33kV Source (400/1A)"

    if " | " in choice:
        target_ss, rest = choice.split(" | ", 1)
        target_fdr = rest.rsplit(" (", 1)[0].strip()
        match = full_df[
            (full_df["Substation"].astype(str).str.upper() == target_ss.strip().upper()) &
            (full_df["Feeder"].astype(str).str.strip() == target_fdr)
        ]
        if not match.empty:
            r = match.iloc[0]
            return r, f"{r['Substation']} - {r['Feeder']} ({r['Voltage']})"

    return pd.Series(MPPTCL_DEFAULT_RELAY), "MPPTCL 33kV Source (400/1A)"

def evaluate_element_audit(up_row, row, fault_type="OC", margin_sec=0.100, oc_limit_cap=None):
    """Evaluates 100ms High-Set and TMS coordination for a single element ('OC' or 'EF')."""
    curr_tms = pd.to_numeric(row.get(f"{fault_type} TMS"), errors="coerce")
    curr_inst = pd.to_numeric(row.get(f"{fault_type} Inst (A)"), errors="coerce")
    up_tms = pd.to_numeric(up_row.get(f"{fault_type} TMS"), errors="coerce")

    if pd.isna(curr_tms) or float(curr_tms) <= 0:
        return None, "FAIL", "FAIL", f"Missing/invalid {fault_type} TMS."

    final_limit, _, _, _, _, msg = calculate_high_set_limit(
        up_row, row, fault_type=fault_type, margin=margin_sec
    )

    # Practical protection rule: EF High-Set should not exceed OC High-Set limit
    if fault_type == "EF" and final_limit is not None and oc_limit_cap is not None and final_limit > oc_limit_cap:
        final_limit = oc_limit_cap
        msg = f"EF capped by OC HS limit ({oc_limit_cap:.0f} A)."

    tms_fail = False
    notes = []
    if "fails at pick-up" in msg.lower():
        tms_fail = True
        notes.append(f"{fault_type} TMS margin < 100ms at pick-up.")
    elif pd.notna(up_tms) and row["Voltage"] == up_row["Voltage"] and float(curr_tms) >= float(up_tms):
        tms_fail = True
        notes.append(f"{fault_type} TMS {curr_tms:.4f} >= upstream {up_tms:.4f}.")
    elif final_limit is None:
        tms_fail = True
        notes.append(msg)

    tms_status = "FAIL" if tms_fail else "PASS"

    if pd.isna(curr_inst) or float(curr_inst) <= 0:
        if final_limit is not None:
            hs_status = "PASS (No HS)"
            notes.append(f"Set {fault_type} HS <= {final_limit:.0f}A if enabled.")
        else:
            hs_status = "FAIL"
            notes.append(f"No safe {fault_type} HS limit.")
    else:
        if final_limit is None:
            hs_status = "FAIL"
            notes.append(f"Existing {fault_type} HS {curr_inst:.0f}A unsafe ({msg})")
        elif float(curr_inst) <= float(final_limit) * 1.005:
            hs_status = f"PASS ({curr_inst:.0f}A <= {final_limit:.0f}A)"
        else:
            hs_status = f"FAIL ({curr_inst:.0f}A > {final_limit:.0f}A)"
            notes.append(f"Reduce {fault_type} HS from {curr_inst:.0f}A to <= {final_limit:.0f}A.")

    rec_val = round(float(final_limit), 1) if final_limit is not None else np.nan
    return rec_val, hs_status, tms_status, " | ".join(notes) if notes else msg

def run_hierarchical_audit(df, ss_upstream_map=None, margin_sec=0.100):
    """
    Audits BOTH Overcurrent (OC) and Earth Fault (EF) across the substation hierarchy
    and external upstream source (MPPTCL Default or Parent Substation).
    """
    if df is None or df.empty:
        return enforce_float_dtypes(pd.DataFrame(columns=COLUMNS))

    ss_upstream_map = ss_upstream_map or {}
    work_df = enforce_float_dtypes(df.copy())
    for t_col in TEXT_COLUMNS:
        work_df[t_col] = work_df[t_col].fillna("").astype(object)
    work_df["_tier_num"] = 4

    for idx, row in work_df.iterrows():
        t_num, t_label = classify_hierarchy_level(
            row.get("Voltage", "11 kV"), row.get("Feeder", ""), row.get("Hierarchy", "")
        )
        work_df.at[idx, "_tier_num"] = t_num
        work_df.at[idx, "Hierarchy"] = str(t_label)
        if pd.isna(row.get("Parent Relay")):
            work_df.at[idx, "Parent Relay"] = ""
        work_df.at[idx, "Upstream Ref"] = "Root / Source"
        work_df.at[idx, "100ms OC HS Check"] = "N/A"
        work_df.at[idx, "Rec. OC HS <= (A)"] = np.nan
        work_df.at[idx, "OC TMS Check"] = "PASS"
        work_df.at[idx, "100ms EF HS Check"] = "N/A"
        work_df.at[idx, "Rec. EF HS <= (A)"] = np.nan
        work_df.at[idx, "EF TMS Check"] = "PASS"
        work_df.at[idx, "Audit Note"] = "Top-level relay."

    work_df = work_df.sort_values(by=["Substation", "_tier_num", "Feeder"]).reset_index(drop=True)

    for ss_name, grp in work_df.groupby("Substation", sort=False):
        for idx in grp.index.tolist():
            row = work_df.loc[idx]
            curr_tier = int(row["_tier_num"])

            parent_name = str(row.get("Parent Relay", "")).strip()
            up_row = None
            up_label = ""

            # 1. Explicit local Parent Relay inside same substation
            if parent_name and parent_name != "Root / Source":
                match = grp[grp["Feeder"].astype(str).str.strip() == parent_name]
                if not match.empty:
                    up_row = match.iloc[0]
                    up_label = f"{up_row['Feeder']} ({up_row['Voltage']})"

            # 2. Implicit immediate upstream tier inside same substation
            if up_row is None:
                upstream_candidates = grp[grp["_tier_num"] < curr_tier]
                if not upstream_candidates.empty:
                    immediate_up_tier = upstream_candidates["_tier_num"].max()
                    up_row = upstream_candidates[upstream_candidates["_tier_num"] == immediate_up_tier].iloc[0]
                    up_label = f"{up_row['Feeder']} ({up_row['Voltage']})"

            # 3. Cross-substation / MPPTCL Default source for top-level relay of this substation
            if up_row is None:
                if str(row.get("Division", "")).upper() == "MPPTCL":
                    work_df.at[idx, "Upstream Ref"] = "MPPTCL Grid Source"
                    work_df.at[idx, "100ms OC HS Check"] = "SOURCE"
                    work_df.at[idx, "100ms EF HS Check"] = "SOURCE"
                    work_df.at[idx, "Audit Note"] = "MPPTCL reference source relay (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000)."
                    continue
                up_row, up_label = resolve_external_upstream_row(ss_upstream_map, ss_name, work_df)

            work_df.at[idx, "Upstream Ref"] = str(up_label)

            # Evaluate Overcurrent (OC)
            rec_oc, oc_hs_st, oc_tms_st, oc_note = evaluate_element_audit(
                up_row, row, fault_type="OC", margin_sec=margin_sec
            )
            work_df.at[idx, "Rec. OC HS <= (A)"] = rec_oc
            work_df.at[idx, "100ms OC HS Check"] = oc_hs_st
            work_df.at[idx, "OC TMS Check"] = oc_tms_st

            # Evaluate Earth Fault (EF) — capped by OC limit if OC limit exists
            oc_cap_val = float(rec_oc) if pd.notna(rec_oc) else None
            rec_ef, ef_hs_st, ef_tms_st, ef_note = evaluate_element_audit(
                up_row, row, fault_type="EF", margin_sec=margin_sec, oc_limit_cap=oc_cap_val
            )
            work_df.at[idx, "Rec. EF HS <= (A)"] =