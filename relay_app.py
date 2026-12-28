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
**Hierarchical Constraint Mode (Dyn11 PTR Zero-Sequence Isolation):** 
* **Phase Overcurrent (OC):** Coordinated across the full hierarchy (`MPPTCL Source → 33kV In → 33kV Outgoing / 33kV PTR → 11kV Main PTR → 11kV Feeders`).
* **Earth Fault (EF):** 
  * **33kV Outgoing Feeders** grade against **33kV Incoming** (or **MPPTCL Default** if no 33kV In).
  * **33kV PTR Protection** (Delta side) stores EF entries for record-keeping, but **EF coordination is ignored** vs. 33kV In / MPPTCL.
  * **11kV Side** grades `11kV Feeder → 11kV Main PTR` only (isolated from 33kV by the Delta-Star PTR).
* **MPPTCL Defaults:** `400/1A CT` | `OC 75% (300 A), 1.3 Sec, TMS 0.1000` | `EF 20% (80 A), 1.3 Sec, TMS 0.1000`.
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
    "PTR MVA", "PTR %Z",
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
    "CT (A)", "PTR MVA", "PTR %Z",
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

def is_33kv_ptr_relay(row):
    """Returns True if the relay represents a 33kV side PTR protection bay (Delta winding)."""
    v = parse_voltage(row.get("Voltage", "11 kV"))
    role = str(row.get("Hierarchy", ""))
    fn = str(row.get("Feeder", "")).lower()
    return ("33kV PTR" in role) or (
        v >= 30 and any(k in fn for k in ["ptr", "mva", "trafo", "transformer", "tx"])
    )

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

def calculate_ptr_sc(v_ll_kv, ptr_mva, ptr_z_pct):
    """Calculates PTR Full Load Current and Max 3-Phase Short-Circuit Current from MVA and %Z."""
    if ptr_mva and pd.notna(ptr_mva) and float(ptr_mva) > 0 and ptr_z_pct and pd.notna(ptr_z_pct) and float(ptr_z_pct) > 0:
        i_fl = (float(ptr_mva) * 1e6) / (math.sqrt(3) * v_ll_kv * 1000.0)
        i_sc = i_fl / (float(ptr_z_pct) / 100.0)
        return round(i_fl, 2), round(i_sc, 2)
    return None, None

def calculate_high_set_limit(up_row, down_row, fault_type="OC", margin=0.100, max_fc=50000):
    down_v = parse_voltage(down_row["Voltage"])
    up_v = parse_voltage(up_row["Voltage"])

    # Delta-Star (Dyn11) isolation:
    # 1) Never coordinate EF across different voltage levels (33kV <-> 11kV)
    # 2) Never coordinate 33kV PTR EF with 33kV In or MPPTCL source (33kV side of PTR is Delta)
    if fault_type == "EF":
        if is_33kv_ptr_relay(down_row):
            return None, None, None, None, down_v / up_v, "Ignored (33kV PTR Delta side — no EF grading vs 33kV In / MPPTCL)."
        if down_v != up_v:
            return None, None, None, None, down_v / up_v, "Not Required (Delta-Star PTR isolates zero-sequence EF)."

    trans_ratio = down_v / up_v 
    c_down = CURVE_CONSTANTS.get(down_row["Curve"], 0.0607)
    c_up = CURVE_CONSTANTS.get(up_row["Curve"], 0.0607)
    
    down_pu = pd.to_numeric(down_row.get(f"{fault_type} Pick-up (A)"), errors="coerce")
    down_tms = pd.to_numeric(down_row.get(f"{fault_type} TMS"), errors="coerce")
    up_pu = pd.to_numeric(up_row.get(f"{fault_type} Pick-up (A)"), errors="coerce")
    up_tms = pd.to_numeric(up_row.get(f"{fault_type} TMS"), errors="coerce")

    if pd.isna(down_pu) or pd.isna(up_pu) or pd.isna(down_tms) or pd.isna(up_tms):
        return None, None, None, None, trans_ratio, f"{fault_type} Pick-up or TMS missing."

    # PTR %Z 3-phase through-fault ceiling for OC
    physical_ceiling = None
    if fault_type == "OC":
        _, up_sc = calculate_ptr_sc(up_v, up_row.get("PTR MVA"), up_row.get("PTR %Z"))
        _, down_sc = calculate_ptr_sc(down_v, down_row.get("PTR MVA"), down_row.get("PTR %Z"))
        sc_ceilings = []
        if down_sc:
            sc_ceilings.append(down_sc)
        if up_sc:
            sc_ceilings.append(up_sc / trans_ratio)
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
        msg = f"OC capped by PTR %Z SC limit ({physical_ceiling:.0f} A)."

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
    down_v = parse_voltage(row.get("Voltage", "11 kV"))
    up_v = parse_voltage(up_row.get("Voltage", "33 kV"))

    # Ignore EF coordination for 33kV PTR bays (vs 33kV In or MPPTCL) and across voltage levels
    if fault_type == "EF" and is_33kv_ptr_relay(row):
        return (
            np.nan,
            "N/A (33kV PTR Delta)",
            "N/A (33kV PTR Delta)",
            "EF entry stored; grading ignored vs 33kV In / MPPTCL (Delta side)."
        )
    if fault_type == "EF" and down_v != up_v:
        return (
            np.nan,
            "N/A (Delta PTR)",
            "N/A (Delta PTR)",
            "Isolated by 33/11kV Delta winding (no EF grading needed)."
        )

    curr_tms = pd.to_numeric(row.get(f"{fault_type} TMS"), errors="coerce")
    curr_inst = pd.to_numeric(row.get(f"{fault_type} Inst (A)"), errors="coerce")
    up_tms = pd.to_numeric(up_row.get(f"{fault_type} TMS"), errors="coerce")

    if pd.isna(curr_tms) or float(curr_tms) <= 0:
        return np.nan, "FAIL", "FAIL", f"Missing/invalid {fault_type} TMS."

    final_limit, _, _, _, _, msg = calculate_high_set_limit(
        up_row, row, fault_type=fault_type, margin=margin_sec
    )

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
    Audits Overcurrent (OC) across full hierarchy and Earth Fault (EF) strictly within
    each voltage level, ignoring 33kV PTR EF coordination against 33kV In / MPPTCL.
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

            if parent_name and parent_name != "Root / Source":
                match = grp[grp["Feeder"].astype(str).str.strip() == parent_name]
                if not match.empty:
                    up_row = match.iloc[0]
                    up_label = f"{up_row['Feeder']} ({up_row['Voltage']})"

            if up_row is None:
                upstream_candidates = grp[grp["_tier_num"] < curr_tier]
                if not upstream_candidates.empty:
                    immediate_up_tier = upstream_candidates["_tier_num"].max()
                    up_row = upstream_candidates[upstream_candidates["_tier_num"] == immediate_up_tier].iloc[0]
                    up_label = f"{up_row['Feeder']} ({up_row['Voltage']})"

            if up_row is None:
                if str(row.get("Division", "")).upper() == "MPPTCL":
                    work_df.at[idx, "Upstream Ref"] = "MPPTCL Grid Source"
                    work_df.at[idx, "100ms OC HS Check"] = "SOURCE"
                    work_df.at[idx, "100ms EF HS Check"] = "SOURCE"
                    work_df.at[idx, "Audit Note"] = "MPPTCL reference source relay (400/1A, OC 300A, EF 80A, 1.3s, TMS 0.1000)."
                    continue
                up_row, up_label = resolve_external_upstream_row(ss_upstream_map, ss_name, work_df)

            work_df.at[idx, "Upstream Ref"] = str(up_label)

            rec_oc, oc_hs_st, oc_tms_st, oc_note = evaluate_element_audit(
                up_row, row, fault_type="OC", margin_sec=margin_sec
            )
            work_df.at[idx, "Rec. OC HS <= (A)"] = rec_oc
            work_df.at[idx, "100ms OC HS Check"] = oc_hs_st
            work_df.at[idx, "OC TMS Check"] = oc_tms_st

            oc_cap_val = float(rec_oc) if pd.notna(rec_oc) else None
            rec_ef, ef_hs_st, ef_tms_st, ef_note = evaluate_element_audit(
                up_row, row, fault_type="EF", margin_sec=margin_sec, oc_limit_cap=oc_cap_val
            )
            work_df.at[idx, "Rec. EF HS <= (A)"] = rec_ef
            work_df.at[idx, "100ms EF HS Check"] = ef_hs_st
            work_df.at[idx, "EF TMS Check"] = ef_tms_st

            work_df.at[idx, "Audit Note"] = f"[OC] {oc_note} || [EF] {ef_note}"

    return enforce_float_dtypes(work_df.drop(columns=["_tier_num"]))

def highlight_coordination_failures(row):
    checks = [
        str(row.get("100ms OC HS Check", "")),
        str(row.get("OC TMS Check", "")),
        str(row.get("100ms EF HS Check", "")),
        str(row.get("EF TMS Check", "")),
    ]
    if any("FAIL" in c for c in checks):
        return ["background-color: #ffebee; color: #b71c1c; font-weight: 500;"] * len(row)
    elif checks[0] == "SOURCE":
        return ["background-color: #e3f2fd; color: #0d47a1; font-weight: 500;"] * len(row)
    elif all(("PASS" in c or "N/A" in c) for c in checks):
        return ["background-color: #e8f5e9; color: #1b5e20;"] * len(row)
    return [""] * len(row)

# --- GOOGLE SHEETS FETCHING ---
@st.cache_data(ttl=300, show_spinner=False)
def fetch_google_sheet_tabs():
    client = get_gspread_client()
    sh = client.open_by_url(GSHEET_URL)
    return [ws.title for ws in sh.worksheets()]

@st.cache_data(ttl=300, show_spinner=False)
def fetch_and_parse_sheet_tab(tab_name):
    client = get_gspread_client()
    sh = client.open_by_url(GSHEET_URL)
    ws = sh.worksheet(tab_name)
    all_values = ws.get_all_values()
    if not all_values or len(all_values) < 2:
        return enforce_float_dtypes(pd.DataFrame(columns=COLUMNS))

    headers = [str(h).strip() for h in all_values[0]]
    rows = all_values[1:]

    if "OC Pick-up (A)" in headers and "Substation" in headers:
        df_saved = pd.DataFrame(rows, columns=headers)
        for col in COLUMNS:
            if col not in df_saved.columns:
                df_saved[col] = np.nan if col in FLOAT_COLUMNS else ""
        df_saved["Division"] = df_saved["Division"].replace("", tab_name).fillna(tab_name)
        return enforce_float_dtypes(df_saved)

    def coalesce_row_by_keywords(r_padded, keywords, exclude=None):
        exclude = exclude or []
        for i, h in enumerate(headers):
            hl = h.lower()
            if any(ex in hl for ex in exclude):
                continue
            if any(k in hl for k in keywords):
                val = r_padded[i].strip()
                if val and val.lower() not in ("nan", "none", "null"):
                    return val
        return ""

    parsed_records = []
    for r in rows:
        r_padded = r + [""] * (len(headers) - len(r))
        div_val = coalesce_row_by_keywords(r_padded, ["division", "name of division", "div"])
        if not div_val:
            continue

        substation_raw = coalesce_row_by_keywords(
            r_padded, ["substation", "sub-station", "s/s", "33/11"], exclude=["feeder", "code"]
        )
        substation_val = substation_raw.upper() if substation_raw else "UNSPECIFIED"

        feeder_val = coalesce_row_by_keywords(
            r_padded, ["name of feeder", "feeder", "bay"], exclude=["voltage", "code"]
        )
        if not feeder_val:
            continue

        raw_voltage = coalesce_row_by_keywords(r_padded, ["feeder voltage", "voltage"])
        voltage_val = normalize_voltage_label(raw_voltage) if raw_voltage else "11 kV"

        raw_ct = coalesce_row_by_keywords(r_padded, ["ct rating", "ct ratio", "ct"])
        ct_pri = parse_ct_primary(raw_ct)

        raw_curve = coalesce_row_by_keywords(r_padded, ["idmt curve", "curve"])
        curve_val = normalize_curve_label(raw_curve)

        raw_oc_pct = coalesce_row_by_keywords(r_padded, ["oc pick", "idmt oc", "overcurrent pick"])
        raw_oc_tms = coalesce_row_by_keywords(r_padded, ["tms value of oc", "oc tms"], exclude=["ef", "earth", "51n", "51g"])
        raw_oc_hs_pct = coalesce_row_by_keywords(r_padded, ["over current high set", "oc high set", "oc inst"], exclude=["ef", "earth"])

        raw_ef_pct = coalesce_row_by_keywords(r_padded, ["earth fault percentage", "idmt earth fault", "ef pick"])
        raw_ef_tms = coalesce_row_by_keywords(r_padded, ["tms value of ef", "ef tms", "earth tms"], exclude=["oc", "overcurrent"])
        raw_ef_hs_pct = coalesce_row_by_keywords(r_padded, ["earth fault high set", "ef high set", "ef inst"], exclude=["oc", "overcurrent"])

        oc_pct = clean_numeric_field(raw_oc_pct)
        oc_tms = clean_numeric_field(raw_oc_tms)
        oc_hs_pct = clean_numeric_field(raw_oc_hs_pct)

        ef_pct = clean_numeric_field(raw_ef_pct)
        ef_tms = clean_numeric_field(raw_ef_tms)
        ef_hs_pct = clean_numeric_field(raw_ef_hs_pct)

        oc_pu_amps = round(ct_pri * (oc_pct / 100.0), 2) if (ct_pri and oc_pct and oc_pct > 0) else None
        oc_inst_amps = round(ct_pri * (oc_hs_pct / 100.0), 2) if (ct_pri and oc_hs_pct and oc_hs_pct > 0) else None
        ef_pu_amps = round(ct_pri * (ef_pct / 100.0), 2) if (ct_pri and ef_pct and ef_pct > 0) else None
        ef_inst_amps = round(ct_pri * (ef_hs_pct / 100.0), 2) if (ct_pri and ef_hs_pct and ef_hs_pct > 0) else None

        ptr_mva_inferred = None
        m_mva = re.search(r"(\d+(?:\.\d+)?)\s*MVA", feeder_val.upper())
        if m_mva:
            ptr_mva_inferred = float(m_mva.group(1))

        parsed_records.append({
            "Division": div_val,
            "Substation": substation_val,
            "Feeder": feeder_val,
            "Voltage": voltage_val,
            "CT (A)": ct_pri,
            "Curve": curve_val,
            "PTR MVA": ptr_mva_inferred,
            "PTR %Z": None,
            "OC Pick-up (A)": oc_pu_amps,
            "OC TMS": float(oc_tms) if oc_tms is not None else np.nan,
            "OC Inst (A)": oc_inst_amps,
            "EF Pick-up (A)": ef_pu_amps,
            "EF TMS": float(ef_tms) if ef_tms is not None else np.nan,
            "EF Inst (A)": ef_inst_amps,
            "Parent Relay": ""
        })

    return enforce_float_dtypes(pd.DataFrame(parsed_records, columns=BASE_COLUMNS + ["Parent Relay"]))

def sanitize_tab_name(raw_name):
    if not raw_name or pd.isna(raw_name) or str(raw_name).strip() == "":
        return datetime.now().strftime("%d-%b-%Y")
    clean = re.sub(r'[\\/*?:\[\]]', '-', str(raw_name).strip().upper())
    return clean[:95]

def sync_to_gsheet(dataframe, mode="overwrite", division_tab=None):
    client = get_gspread_client()
    sh = client.open_by_url(GSHEET_URL)
    tab_name = sanitize_tab_name(division_tab)
    clean_df = dataframe.fillna("").astype(str)
    
    try:
        worksheet = sh.worksheet(tab_name)
        if mode == "overwrite":
            worksheet.clear()
            data_to_write = [clean_df.columns.values.tolist()] + clean_df.values.tolist()
            worksheet.update(values=data_to_write, range_name="A1")
        elif mode == "append":
            existing_records = worksheet.get_all_values()
            if not existing_records:
                worksheet.append_row(clean_df.columns.values.tolist())
            worksheet.append_rows(clean_df.values.tolist())
    except gspread.exceptions.WorksheetNotFound:
        worksheet = sh.add_worksheet(title=tab_name, rows="200", cols="35")
        data_to_write = [clean_df.columns.values.tolist()] + clean_df.values.tolist()
        worksheet.update(values=data_to_write, range_name="A1")
    return tab_name

def sync_analytics_to_gsheet(analytics_data):
    client = get_gspread_client()
    sh = client.open_by_url(GSHEET_URL)
    tab_name = "Analytics_" + datetime.now().strftime("%d-%b-%Y")
    headers = list(analytics_data.keys())
    values = [str(v) if pd.notna(v) and v is not None else "N/A" for v in analytics_data.values()]
    try:
        worksheet = sh.worksheet(tab_name)
        existing_records = worksheet.get_all_values()
        if not existing_records:
            worksheet.append_row(headers)
        worksheet.append_row(values)
    except gspread.exceptions.WorksheetNotFound:
        worksheet = sh.add_worksheet(title=tab_name, rows="200", cols="25")
        worksheet.append_row(headers)
        worksheet.append_row(values)
    return tab_name

# --- SESSION STATE DEFAULTS ---
if "wf_role" not in st.session_state:
    st.session_state["wf_role"] = "1. 33kV Incoming"
if "wf_voltage" not in st.session_state:
    st.session_state["wf_voltage"] = "33 kV"
if "wf_parent" not in st.session_state:
    st.session_state["wf_parent"] = "Root / Source"
if "ss_upstream_map" not in st.session_state:
    st.session_state["ss_upstream_map"] = {}

# Load DB
db_df = load_db()

plot_template = "plotly_white"
sync_gsheet_auto = st.sidebar.toggle("☁️ Auto-Sync to Google Sheets", value=True)

# -------------------------------------------------------------------------
# FETCH & IMPORT FROM GOOGLE SHEET ('Form Responses 1' & SAVED TABS)
# -------------------------------------------------------------------------
with st.expander("📥 Fetch Relay Settings from Google Sheet ('Form Responses 1' & Saved Tabs)", expanded=False):
    try:
        available_tabs = fetch_google_sheet_tabs()
        default_tab_idx = available_tabs.index("Form Responses 1") if "Form Responses 1" in available_tabs else 0
        
        imp_col1, imp_col2, imp_col3, imp_col4 = st.columns([1.2, 1.2, 1.3, 1.3])
        with imp_col1:
            selected_tab = st.selectbox("1️⃣ Select Sheet Tab", available_tabs, index=default_tab_idx)
            if st.button("🔄 Refresh Sheet Data"):
                st.cache_data.clear()
                st.rerun()

        df_sheet_raw = fetch_and_parse_sheet_tab(selected_tab)

        if not df_sheet_raw.empty:
            filled_divisions = sorted([
                d for d in df_sheet_raw["Division"].dropna().unique().tolist()
                if str(d).strip() != ""
            ])
            with imp_col2:
                sel_div_import = st.selectbox("2️⃣ Select Division (Populated Only)", filled_divisions, index=0)

            df_div_filtered = df_sheet_raw[df_sheet_raw["Division"] == sel_div_import]
            filled_substations = sorted([
                s for s in df_div_filtered["Substation"].dropna().unique().tolist()
                if str(s).strip() != ""
            ])
            with imp_col3:
                sel_ss_import = st.selectbox(
                    "3️⃣ Select Substation",
                    ["ALL SUBSTATIONS"] + filled_substations,
                    index=0
                )

            if sel_ss_import != "ALL SUBSTATIONS":
                df_to_import = df_div_filtered[df_div_filtered["Substation"] == sel_ss_import].copy()
            else:
                df_to_import = df_div_filtered.copy()

            with imp_col4:
                st.metric("Matching Relay Rows", f"{len(df_to_import)} Feeders", f"Division: {sel_div_import}")
                b_rep, b_app = st.columns(2)
                if b_rep.button("⬇️ Load & Audit (Replace)", type="primary", use_container_width=True):
                    audited = run_hierarchical_audit(df_to_import, st.session_state["ss_upstream_map"])
                    save_db(audited)
                    st.success(f"Loaded & audited {len(audited)} rows for {sel_div_import}!")
                    st.rerun()
                if b_app.button("➕ Append & Audit", use_container_width=True):
                    combined = pd.concat([db_df, df_to_import], ignore_index=True)
                    audited = run_hierarchical_audit(combined, st.session_state["ss_upstream_map"])
                    save_db(audited)
                    st.success(f"Appended & audited {len(df_to_import)} rows!")
                    st.rerun()
        else:
            st.info(f"Tab `{selected_tab}` has no populated relay rows.")
    except Exception as e:
        st.warning(f"⚠️ Could not connect to Google Sheet to fetch data: {e}")

# -------------------------------------------------------------------------
# PER-SUBSTATION UPSTREAM 33kV SOURCE LINKER (MPPTCL DEFAULT OR PARENT S/S)
# -------------------------------------------------------------------------
if not db_df.empty:
    with st.expander("🔗 Link Each Substation to Its Upstream 33kV Source (MPPTCL Default / Parent Substation)", expanded=True):
        st.caption(
            "Default MPPTCL 132/33 kV Source: **CT 400/1A** | **OC 75% (300 A), 1.3 Sec, TMS 0.1000** | "
            "**EF 20% (80 A), 1.3 Sec, TMS 0.1000**. Select a different upstream 33kV relay for substations fed via another 33/11kV substation."
        )
        all_ss = sorted([s for s in db_df["Substation"].dropna().unique().tolist() if str(s).strip()])
        candidate_33kv_relays = [
            f"{r['Substation']} | {r['Feeder']} ({r['Voltage']})"
            for _, r in db_df.iterrows()
            if parse_voltage(r.get("Voltage", "11 kV")) >= 30
        ]

        cols_map = st.columns(min(3, max(1, len(all_ss))))
        for i, ss_name in enumerate(all_ss):
            if ss_name == "MPPTCL_132KV_SS":
                continue
            ss_options = [MPPTCL_DEFAULT_LABEL] + [
                opt for opt in candidate_33kv_relays if not opt.startswith(f"{ss_name} | ")
            ]
            current_choice = st.session_state["ss_upstream_map"].get(ss_name, MPPTCL_DEFAULT_LABEL)
            default_idx = ss_options.index(current_choice) if current_choice in ss_options else 0
            with cols_map[i % len(cols_map)]:
                chosen = st.selectbox(
                    f"Upstream Source for **{ss_name}**",
                    ss_options,
                    index=default_idx,
                    key=f"upstream_map_{ss_name}"
                )
                st.session_state["ss_upstream_map"][ss_name] = chosen

    db_df = run_hierarchical_audit(db_df, st.session_state["ss_upstream_map"])

# --- SIDEBAR: GUIDED UPSTREAM / DOWNSTREAM RELAY ENTRY ---
st.sidebar.header("1. Division & Substation")
division = st.sidebar.text_input("Division Name (Target Sheet Tab)", value="Chaurai")
substation = st.sidebar.text_input("Substation Name", placeholder="e.g. Chaurai", value="CHAURAI")
substation_clean = substation.strip().upper() if substation else ""

existing_ss_df = db_df[db_df["Substation"].astype(str).str.upper() == substation_clean] if (not db_df.empty and substation_clean) else pd.DataFrame()
existing_feeders = existing_ss_df["Feeder"].dropna().astype(str).tolist() if not existing_ss_df.empty else []

st.sidebar.header("2. Hierarchy & Position (Up / Down)")
ROLE_OPTIONS = [
    "1. 33kV Incoming",
    "2a. 33kV Outgoing",
    "2b. 33kV PTR Protection",
    "3. 11kV Main PTR",
    "4. 11kV Feeder",
]
ROLE_VOLTAGE_DEFAULT = {
    "1. 33kV Incoming": "33 kV",
    "2a. 33kV Outgoing": "33 kV",
    "2b. 33kV PTR Protection": "33 kV",
    "3. 11kV Main PTR": "11 kV",
    "4. 11kV Feeder": "11 kV",
}

if existing_feeders:
    entry_direction = st.sidebar.radio(
        "Next Entry Position",
        [
            "Downstream (Child of selected relay)",
            "Upstream (New parent above selected relay)",
            "New Root / Start of Substation"
        ],
        index=0
    )
else:
    entry_direction = "New Root / Start of Substation"
    st.sidebar.info("Start with **33kV Incoming** for this substation (graded against MPPTCL Default or selected upstream S/S).")

if entry_direction != "New Root / Start of Substation" and existing_feeders:
    default_p_idx = existing_feeders.index(st.session_state["wf_parent"]) if st.session_state["wf_parent"] in existing_feeders else (len(existing_feeders) - 1)
    ref_relay_name = st.sidebar.selectbox(
        "Reference Relay in " + (substation_clean or "Substation"),
        existing_feeders,
        index=default_p_idx
    )
else:
    ref_relay_name = "Root / Source"

default_role_idx = ROLE_OPTIONS.index(st.session_state["wf_role"]) if st.session_state["wf_role"] in ROLE_OPTIONS else 0
relay_role = st.sidebar.selectbox("Relay Protection Stage", ROLE_OPTIONS, index=default_role_idx)

if existing_feeders:
    incoming_candidates = [
        r["Feeder"] for _, r in existing_ss_df.iterrows()
        if "33kV Incoming" in str(r.get("Hierarchy", ""))
    ]
    if st.sidebar.button("🔀 Start Another 33kV PTR Bank"):
        st.session_state["wf_role"] = "2b. 33kV PTR Protection"
        st.session_state["wf_voltage"] = "33 kV"
        if incoming_candidates:
            st.session_state["wf_parent"] = incoming_candidates[0]
        st.rerun()

feeder = st.sidebar.text_input("Feeder / Bay Name", placeholder="e.g. 33kV PTR-1 or 11kV Main PTR-1", value="")
default_v = ROLE_VOLTAGE_DEFAULT.get(relay_role, "11 kV")
voltage_level = st.sidebar.selectbox("Voltage Level", ["132 kV", "33 kV", "11 kV"], index=["132 kV", "33 kV", "11 kV"].index(default_v))
ct_rating = st.sidebar.number_input("CT Rating (Primary Amps)", min_value=10.0, step=50.0, value=None)
curve_type = st.sidebar.selectbox("Curve Type", list(CURVE_CONSTANTS.keys()), index=0)

st.sidebar.header("3. PTR Impedance (Optional)")
ptr_mva = st.sidebar.number_input("PTR Capacity (MVA) [Optional]", min_value=0.5, step=0.5, value=None)
ptr_z_pct = st.sidebar.number_input("PTR Impedance (%Z) [Optional]", min_value=1.0, step=0.05, value=None)

v_num_sidebar = parse_voltage(voltage_level)
i_fl_prev, i_sc_prev = calculate_ptr_sc(v_num_sidebar, ptr_mva, ptr_z_pct)
if i_sc_prev:
    st.sidebar.info(f"PTR Full Load: **{i_fl_prev} A** | Max 3Ph Fault (%Z): **{i_sc_prev} A**")

st.sidebar.header("4. Phase Overcurrent (OC)")
oc_pickup = st.sidebar.number_input("OC Pick-up (A)", min_value=1.0, step=5.0, value=None)
oc_tms = st.sidebar.number_input("OC TMS", min_value=0.005, max_value=5.0, step=0.005, format="%.4f", value=None)
oc_inst = st.sidebar.number_input("OC Inst / High-Set (A) [Optional]", min_value=10.0, step=10.0, value=None)

st.sidebar.header("5. Earth Fault (EF)")
if relay_role == "2b. 33kV PTR Protection":
    st.sidebar.caption("ℹ️ Stored for record; 33kV PTR EF is **not** coordinated vs. 33kV In / MPPTCL (Delta side).")
ef_pickup = st.sidebar.number_input("EF Pick-up (A)", min_value=1.0, step=1.0, value=None)
ef_tms = st.sidebar.number_input("EF TMS", min_value=0.005, max_value=5.0, step=0.005, format="%.4f", value=None)
ef_inst = st.sidebar.number_input("EF Inst / High-Set (A) [Optional]", min_value=10.0, step=10.0, value=None)

if st.sidebar.button("💾 Save Relay & Advance Step", type="primary"):
    if not substation_clean or not feeder.strip() or ct_rating is None:
        st.sidebar.error("⚠️ Please fill out Substation, Feeder/Bay Name, and CT Rating.")
    else:
        feeder_clean = feeder.strip()
        parent_to_save = "Root / Source" if entry_direction != "Downstream (Child of selected relay)" else ref_relay_name

        new_row = enforce_float_dtypes(pd.DataFrame([{
            "Division": division.strip() if division else "General",
            "Substation": substation_clean,
            "Feeder": feeder_clean,
            "Voltage": voltage_level,
            "CT (A)": float(ct_rating),
            "Curve": curve_type,
            "PTR MVA": float(ptr_mva) if ptr_mva is not None else np.nan,
            "PTR %Z": float(ptr_z_pct) if ptr_z_pct is not None else np.nan,
            "OC Pick-up (A)": float(oc_pickup) if oc_pickup is not None else np.nan,
            "OC TMS": round(float(oc_tms), 4) if oc_tms is not None else np.nan,
            "OC Inst (A)": float(oc_inst) if oc_inst is not None else np.nan,
            "EF Pick-up (A)": float(ef_pickup) if ef_pickup is not None else np.nan,
            "EF TMS": round(float(ef_tms), 4) if ef_tms is not None else np.nan,
            "EF Inst (A)": float(ef_inst) if ef_inst is not None else np.nan,
            "Hierarchy": relay_role,
            "Parent Relay": parent_to_save
        }]))

        combined_df = pd.concat([db_df, new_row], ignore_index=True)

        if entry_direction == "Upstream (New parent above selected relay)" and ref_relay_name != "Root / Source":
            mask = (combined_df["Substation"] == substation_clean) & (combined_df["Feeder"] == ref_relay_name)
            combined_df.loc[mask, "Parent Relay"] = feeder_clean

        updated_db = run_hierarchical_audit(combined_df, st.session_state["ss_upstream_map"])
        save_db(updated_db)

        if relay_role == "1. 33kV Incoming":
            st.session_state["wf_role"] = "2b. 33kV PTR Protection"
            st.session_state["wf_parent"] = feeder_clean
        elif relay_role == "2b. 33kV PTR Protection":
            st.session_state["wf_role"] = "3. 11kV Main PTR"
            st.session_state["wf_parent"] = feeder_clean
        elif relay_role == "3. 11kV Main PTR":
            st.session_state["wf_role"] = "4. 11kV Feeder"
            st.session_state["wf_parent"] = feeder_clean
        elif relay_role == "4. 11kV Feeder":
            st.session_state["wf_role"] = "4. 11kV Feeder"
            st.session_state["wf_parent"] = parent_to_save
        else:
            st.session_state["wf_parent"] = feeder_clean

        st.sidebar.success(f"Saved `{feeder_clean}` and linked to `{parent_to_save}`!")
        
        if sync_gsheet_auto:
            try:
                tab_created = sync_to_gsheet(updated_db[updated_db["Division"] == division.strip()], mode="overwrite", division_tab=division)
                st.sidebar.success(f"☁️ Synced to Google Sheet tab: **{tab_created}**")
            except Exception as e:
                st.sidebar.error(f"Google Sheet Sync Failed: {e}")
        st.rerun()

st.divider()

# --- HIGHLIGHTED COORDINATION AUDIT SUMMARY (OC + EF) ---
if not db_df.empty:
    total_rows = len(db_df)
    oc_hs_fails = int(db_df["100ms OC HS Check"].astype(str).str.contains("FAIL", na=False).sum())
    oc_tms_fails = int(db_df["OC TMS Check"].astype(str).str.contains("FAIL", na=False).sum())
    ef_hs_fails = int(db_df["100ms EF HS Check"].astype(str).str.contains("FAIL", na=False).sum())
    ef_tms_fails = int(db_df["EF TMS Check"].astype(str).str.contains("FAIL", na=False).sum())

    kpi1, kpi2, kpi3, kpi4, kpi5 = st.columns(5)
    kpi1.metric("Total Relays Audited", f"{total_rows} Bays")
    kpi2.metric("100ms OC HS FAIL", f"{oc_hs_fails}", delta="Reduce OC HS" if oc_hs_fails > 0 else "OC HS OK", delta_color="inverse" if oc_hs_fails > 0 else "normal")
    kpi3.metric("OC TMS FAIL", f"{oc_tms_fails}", delta="Check OC TMS" if oc_tms_fails > 0 else "OC TMS OK", delta_color="inverse" if oc_tms_fails > 0 else "normal")
    kpi4.metric("100ms EF HS FAIL", f"{ef_hs_fails}", delta="Reduce EF HS" if ef_hs_fails > 0 else "EF HS OK", delta_color="inverse" if ef_hs_fails > 0 else "normal")
    kpi5.metric("EF TMS FAIL", f"{ef_tms_fails}", delta="Check EF TMS" if ef_tms_fails > 0 else "EF TMS OK", delta_color="inverse" if ef_tms_fails > 0 else "normal")

    st.subheader("🚨 Substation Hierarchy Coordination Status — OC & EF (33kV PTR Delta EF Ignored)")
    summary_cols = [
        "Substation", "Hierarchy", "Feeder", "Upstream Ref",
        "OC Pick-up (A)", "OC TMS", "OC Inst (A)", "Rec. OC HS <= (A)", "100ms OC HS Check", "OC TMS Check",
        "EF Pick-up (A)", "EF TMS", "EF Inst (A)", "Rec. EF HS <= (A)", "100ms EF HS Check", "EF TMS Check",
        "Audit Note"
    ]
    styled_audit = (
        db_df[summary_cols]
        .style.apply(highlight_coordination_failures, axis=1)
        .format({
            "OC Pick-up (A)": "{:.2f}",
            "OC TMS": "{:.4f}",
            "OC Inst (A)": "{:.1f}",
            "Rec. OC HS <= (A)": "{:.1f}",
            "EF Pick-up (A)": "{:.2f}",
            "EF TMS": "{:.4f}",
            "EF Inst (A)": "{:.1f}",
            "Rec. EF HS <= (A)": "{:.1f}",
        }, na_rep="—")
    )
    st.dataframe(styled_audit, use_container_width=True)

# --- DATABASE TABLE (EDITABLE) & MARGIN ANALYTICS ---
col_table, col_calc = st.columns([2.2, 1])

with col_table:
    st.subheader("Coordination Database (Editable)")
    if not db_df.empty:
        db_df = enforce_float_dtypes(db_df)
        edited_df = st.data_editor(
            db_df,
            num_rows="dynamic",
            use_container_width=True,
            column_config={
                "CT (A)": st.column_config.NumberColumn("CT (A)", format="%.1f", step=10.0),
                "PTR MVA": st.column_config.NumberColumn("PTR MVA", format="%.2f", step=0.5),
                "PTR %Z": st.column_config.NumberColumn("PTR %Z", format="%.2f", step=0.05),
                "OC Pick-up (A)": st.column_config.NumberColumn("OC Pick-up (A)", format="%.2f", step=1.0),
                "OC TMS": st.column_config.NumberColumn("OC TMS", min_value=0.005, max_value=5.0, step=0.005, format="%.4f"),
                "OC Inst (A)": st.column_config.NumberColumn("OC Inst (A)", format="%.1f", step=10.0),
                "EF Pick-up (A)": st.column_config.NumberColumn("EF Pick-up (A)", format="%.2f", step=1.0),
                "EF TMS": st.column_config.NumberColumn("EF TMS", min_value=0.005, max_value=5.0, step=0.005, format="%.4f"),
                "EF Inst (A)": st.column_config.NumberColumn("EF Inst (A)", format="%.1f", step=10.0),
                "Rec. OC HS <= (A)": st.column_config.NumberColumn("Rec. OC HS <= (A)", format="%.1f", disabled=True),
                "Rec. EF HS <= (A)": st.column_config.NumberColumn("Rec. EF HS <= (A)", format="%.1f", disabled=True),
                "Hierarchy": st.column_config.TextColumn("Hierarchy"),
                "Parent Relay": st.column_config.TextColumn("Parent Relay"),
                "Upstream Ref": st.column_config.TextColumn("Upstream Ref", disabled=True),
                "100ms OC HS Check": st.column_config.TextColumn("100ms OC HS Check", disabled=True),
                "OC TMS Check": st.column_config.TextColumn("OC TMS Check", disabled=True),
                "100ms EF HS Check": st.column_config.TextColumn("100ms EF HS Check", disabled=True),
                "EF TMS Check": st.column_config.TextColumn("EF TMS Check", disabled=True),
                "Audit Note": st.column_config.TextColumn("Audit Note", disabled=True),
            }
        )
        
        btn_col1, btn_col2, btn_col3 = st.columns(3)
        if btn_col1.button("🔄 Commit & Re-Audit Changes", use_container_width=True):
            audited_df = run_hierarchical_audit(enforce_float_dtypes(edited_df), st.session_state["ss_upstream_map"])
            save_db(audited_df)
            st.success("Database updated & 100ms/TMS audit (OC & EF) refreshed!")
            if sync_gsheet_auto:
                try:
                    synced_tabs = []
                    for div_name, grp in audited_df.groupby(audited_df["Division"].fillna("General")):
                        t_name = sync_to_gsheet(grp, mode="overwrite", division_tab=div_name)
                        synced_tabs.append(t_name)
                    st.success(f"☁️ Synced to Division tab(s): **{', '.join(synced_tabs)}**")
                except Exception as e:
                    st.error(f"Google Sheet Sync Failed: {e}")
            st.rerun()
            
        if btn_col2.button("📤 Save to Google Sheet (Division Tabs)", type="secondary", use_container_width=True):
            try:
                audited_df = run_hierarchical_audit(enforce_float_dtypes(edited_df), st.session_state["ss_upstream_map"])
                with st.spinner("Uploading to Google Sheets by Division tab..."):
                    synced_tabs = []
                    for div_name, grp in audited_df.groupby(audited_df["Division"].fillna("General")):
                        t_name = sync_to_gsheet(grp, mode="overwrite", division_tab=div_name)
                        synced_tabs.append(t_name)
                st.success(f"✅ Saved to Division tab(s): **{', '.join(synced_tabs)}**!")
            except Exception as e:
                st.error(f"❌ Failed to save to Google Sheet: {e}")

        if btn_col3.button("🗑️ Clear Table", use_container_width=True):
            save_db(pd.DataFrame(columns=COLUMNS))
            st.session_state["wf_role"] = "1. 33kV Incoming"
            st.session_state["wf_parent"] = "Root / Source"
            st.session_state["ss_upstream_map"] = {}
            st.rerun()
    else:
        st.info("Start in the left sidebar by entering the **33kV Incoming** relay, or expand the Google Sheet importer above.")

# --- MARGIN ANALYTICS & HIGH-SET CALCULATOR ---
with col_calc:
    st.subheader("🔍 Margin Analytics")
    st.markdown("Check any specific Upstream → Downstream relay pair (including MPPTCL Default).")
    
    if not db_df.empty:
        relay_options = [MPPTCL_DEFAULT_LABEL] + [
            f"{row['Substation']} - {row['Feeder']} ({row['Voltage']})" for _, row in db_df.iterrows()
        ]
        
        up_selection = st.selectbox("Select Upstream Relay", relay_options, index=0)
        down_selection = st.selectbox("Select Downstream Relay", relay_options[1:], index=0)
        
        if st.button("Calculate High-Set Limits", type="primary"):
            if up_selection == MPPTCL_DEFAULT_LABEL:
                up_row = pd.Series(MPPTCL_DEFAULT_RELAY)
            else:
                up_idx = relay_options.index(up_selection) - 1
                up_row = db_df.iloc[up_idx]

            down_idx = relay_options.index(down_selection) - 1
            down_row = db_df.iloc[down_idx]
            
            limit_oc, math_oc, ceil_oc, phys_oc, t_ratio, msg_oc = calculate_high_set_limit(up_row, down_row, fault_type="OC")
            limit_ef, math_ef, ceil_ef, phys_ef, _, msg_ef = calculate_high_set_limit(up_row, down_row, fault_type="EF")
            
            if t_ratio != 1.0:
                st.info(f"🔄 **Transformer Reflection (OC only):** Downstream faults are multiplied by **{t_ratio:.3f}**.")
            elif up_row['Voltage'] == down_row['Voltage']:
                st.info("⚡ **Same Voltage Bus:** No transformer reflection applied.")

            st.markdown("---")
            st.markdown("### Phase Overcurrent (OC)")
            if math_oc: st.write(f"📉 **Math Limit:** {math_oc:.0f} A")
            if ceil_oc: st.write(f"🛑 **Upstream Ceiling:** {ceil_oc:.0f} A")
            if phys_oc: st.write(f"🏭 **PTR %Z 3Ph Fault Ceiling:** {phys_oc:.0f} A")
            
            if limit_oc:
                st.error(f"**Required Setting:** Set OC High-Set <= **{limit_oc:.0f} A**")
                st.caption(msg_oc)
                st.session_state['hs_limit_oc'] = limit_oc
            else:
                st.warning(msg_oc)
                
            st.markdown("---")
            st.markdown("### Earth Fault (EF)")
            if is_33kv_ptr_relay(down_row):
                st.info("ℹ️ **Ignored (33kV PTR Delta Side):** EF coordination is not performed between 33kV PTR and 33kV In / MPPTCL.")
            elif t_ratio != 1.0:
                st.info("ℹ️ **Not Required:** 33/11kV Delta-Star (Dyn11) PTR isolates zero-sequence earth faults across voltage levels.")
            else:
                if math_ef: st.write(f"📉 **Math Limit:** {math_ef:.0f} A")
                if ceil_ef: st.write(f"🛑 **Upstream Ceiling:** {ceil_ef:.0f} A")
                if limit_ef:
                    if limit_oc and limit_ef > limit_oc:
                        practical_limit_ef = limit_oc
                        st.error(f"**Required Setting:** Set EF High-Set <= **{practical_limit_ef:.0f} A**")
                        st.caption("*(EF constrained further by practical OC limit).*")
                        st.session_state['hs_limit_ef'] = practical_limit_ef
                        limit_ef = practical_limit_ef
                    else:
                        st.error(f"**Required Setting:** Set EF High-Set <= **{limit_ef:.0f} A**")
                        st.caption(msg_ef)
                        st.session_state['hs_limit_ef'] = limit_ef
                else:
                    st.warning(msg_ef)
                
            st.session_state['hs_down_v'] = parse_voltage(down_row["Voltage"])
            st.session_state['last_analytics'] = {
                "Timestamp": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
                "Division": down_row.get("Division", ""),
                "Upstream Relay": up_selection,
                "Downstream Relay": down_selection,
                "OC Math Limit (A)": round(math_oc, 2) if math_oc else None,
                "OC Ceiling Limit (A)": round(ceil_oc, 2) if ceil_oc else None,
                "OC Recommended Limit (A)": round(limit_oc, 2) if limit_oc else None,
                "OC Message": msg_oc,
                "EF Math Limit (A)": round(math_ef, 2) if math_ef else None,
                "EF Ceiling Limit (A)": round(ceil_ef, 2) if ceil_ef else None,
                "EF Recommended Limit (A)": round(limit_ef, 2) if limit_ef else None,
                "EF Message": msg_ef
            }

        if 'last_analytics' in st.session_state:
            st.markdown("---")
            if st.button("📤 Export Analytics to Sheets"):
                try:
                    with st.spinner("Saving analytics to Google Sheets..."):
                        analytics_tab = sync_analytics_to_gsheet(st.session_state['last_analytics'])
                    st.success(f"✅ Saved calculations to **{analytics_tab}**!")
                except Exception as e:
                    st.error(f"❌ Failed to save analytics: {e}")
    else:
        st.warning("Load or save at least one relay to the database to compare against MPPTCL Default.")

st.divider()

# --- MULTI-CURVE PLOTTING ---
st.subheader("TCC Coordination Plot")

with st.expander("ℹ️ What is a TCC Plot & What Does It Represent?", expanded=False):
    st.markdown("""
    A **TCC (Time–Current Characteristic) Plot** shows how fast each protective relay will trip at any given fault current. It is used to verify **selective coordination**—ensuring the relay closest to a fault trips *first*, while upstream relays wait and act only as backup.

    #### 1. How to Read the Axes (Log–Log Scale)
    * **Horizontal Axis (X) — Fault Current (Amps):** Shows fault magnitude referred to the selected **Chart Base Voltage** (e.g., 33 kV or 11 kV) using the transformer turns ratio ($V_{\\text{down}} / V_{\\text{up}}$).
    * **Vertical Axis (Y) — Operating Time (Seconds):** Shows the tripping delay. A log–log scale lets you compare both slow overload trips (seconds) and fast short-circuit trips (milliseconds) on one chart.

    #### 2. What Each Part of a Curve Represents
    * **Left Vertical Edge (Pick-up):** Minimum current needed to start the relay.
    * **Sloping Curve (IDMT — ANSI 51 / 51N):** Tripping time decreases as fault current increases (`1.3 Sec` or `3.0 Sec` curve). Adjusting **TMS** shifts the curve vertically.
    * **Sharp Vertical Drop (High-Set / Inst — ANSI 50 / 50N):** Instantaneous tripping (~30 ms) for severe close-in faults.
    * **Right-Hand Cutoff (OC only):** Where PTR MVA and `%Z` are entered, the curve stops at the transformer's maximum 3-phase through-fault current.

    #### 3. Rules Applied on Earth Fault (EF) Plots
    * **Voltage Isolation (Dyn11 PTR):** EF plots show only relays on the selected voltage base.
    * **33kV PTR Excluded:** Because the 33kV side of a PTR is Delta-connected, 33kV PTR bays are hidden from EF coordination plots while 33kV Outgoing feeders remain plotted against 33kV In / MPPTCL.
    """)

if not db_df.empty:
    colA, colB, colC = st.columns([1, 2, 1])
    plot_base_str = colA.selectbox("Chart Base Voltage (For visual grading)", ["11 kV", "33 kV", "132 kV"], index=1)
    plot_element = colB.radio("Element to Plot", ["Phase Overcurrent (OC)", "Earth Fault (EF)"], horizontal=True)
    show_mpptcl_curve = colC.checkbox("Overlay MPPTCL Source Curve", value=True)
    
    base_v_val = parse_voltage(plot_base_str)
    fault_type_key = "OC" if "OC" in plot_element else "EF"
    
    fig = go.Figure()
    base_plot_currents = np.logspace(np.log10(10), np.log10(25000), 1000) 

    # For EF, only overlay MPPTCL 33kV source when plotting on the 33kV base
    if show_mpptcl_curve and (fault_type_key == "OC" or base_v_val >= 30):
        m_row = MPPTCL_DEFAULT_RELAY
        m_v = parse_voltage(m_row["Voltage"])
        m_pu = float(m_row[f"{fault_type_key} Pick-up (A)"])
        m_tms = float(m_row[f"{fault_type_key} TMS"])
        m_c = CURVE_CONSTANTS[m_row["Curve"]]
        mx, my = [], []
        for fc_base in base_plot_currents:
            t_m = calc_time(fc_base * (base_v_val / m_v), m_pu, m_tms, m_c)
            if not np.isnan(t_m):
                mx.append(fc_base)
                my.append(t_m)
        fig.add_trace(go.Scatter(
            x=mx, y=my, mode='lines',
            line=dict(color='#0d47a1', width=3, dash='dash'),
            name=f'MPPTCL Default Source (33kV | {fault_type_key} {m_pu:.0f}A, TMS {m_tms:.3f})',
            hovertemplate="Fault: %{x:.0f} A<br>Time: %{y:.3f} s<extra></extra>"
        ))
    
    for _, row in db_df.iterrows():
        row_v_val = parse_voltage(row["Voltage"])
        # For EF plotting: isolate to selected voltage base and skip 33kV PTR Delta bays
        if fault_type_key == "EF" and (row_v_val != base_v_val or is_33kv_ptr_relay(row)):
            continue

        c_const = CURVE_CONSTANTS.get(row["Curve"], 0.0607) 
        pu_val = pd.to_numeric(row.get(f"{fault_type_key} Pick-up (A)"), errors="coerce")
        tms_val = pd.to_numeric(row.get(f"{fault_type_key} TMS"), errors="coerce")
        inst_val = pd.to_numeric(row.get(f"{fault_type_key} Inst (A)"), errors="coerce")
        
        if pd.isna(pu_val) or pd.isna(tms_val):
            continue 
        
        pu_val = float(pu_val)
        tms_val = float(tms_val)
        
        max_phys_base = None
        if fault_type_key == "OC":
            _, sc_max = calculate_ptr_sc(row_v_val, row.get("PTR MVA"), row.get("PTR %Z"))
            if sc_max:
                max_phys_base = sc_max * (row_v_val / base_v_val)

        x_vals, y_vals = [], []
        inst_val_base = float(inst_val) * (row_v_val / base_v_val) if pd.notna(inst_val) and float(inst_val) > 0 else None

        for fc_base in base_plot_currents:
            if max_phys_base and fc_base > max_phys_base:
                continue
            if inst_val_base and fc_base > inst_val_base:
                continue 
            fc_relay = fc_base * (base_v_val / row_v_val)
            t_idmt = calc_time(fc_relay, pu_val, tms_val, c_const)
            if not np.isnan(t_idmt):
                x_vals.append(fc_base)
                y_vals.append(t_idmt)

        upper_plot_bound = max_phys_base if max_phys_base else max(base_plot_currents)
        if inst_val_base and inst_val_base <= upper_plot_bound:
            t_idmt_at_inst = calc_time(inst_val_base * (base_v_val / row_v_val), pu_val, tms_val, c_const)
            if not np.isnan(t_idmt_at_inst):
                x_vals.extend([inst_val_base, inst_val_base, upper_plot_bound])
                y_vals.extend([t_idmt_at_inst, 0.03, 0.03])

        fig.add_trace(go.Scatter(
            x=x_vals, y=y_vals, mode='lines', 
            name=f'{row["Substation"]} | {row["Feeder"]} ({row["Voltage"]})',
            hovertemplate="Fault: %{x:.0f} A<br>Time: %{y:.3f} s<extra></extra>"
        ))

    limit_key = 'hs_limit_oc' if fault_type_key == "OC" else 'hs_limit_ef'
    if limit_key in st.session_state:
        hs_limit_base = st.session_state[limit_key] * (st.session_state['hs_down_v'] / base_v_val)
        fig.add_vline(
            x=hs_limit_base, line_dash="dash", line_color="red", 
            annotation_text=f" Rec. {fault_type_key} High-Set Limit", 
            annotation_position="top right", annotation_font_color="red"
        )

    fig.update_layout(
        template=plot_template,
        xaxis_title=f"Fault Current (Amps) - Referred to {plot_base_str} Base",
        yaxis_title="Operating Time (Seconds)",
        yaxis_type="log", xaxis_type="log",
        hovermode="x unified", height=700,
        legend=dict(yanchor="top", y=0.99, xanchor="right", x=0.99, bgcolor="rgba(255,255,255,0.8)")
    )
    st.plotly_chart(fig, use_container_width=True)
    st.caption(
        "Tip: Hover anywhere on the chart to compare exact operating times (in seconds) across all relays at the same fault current. "
        "Ensure downstream curves remain below upstream curves with at least a 0.100 s (100 ms) vertical gap."
    )
