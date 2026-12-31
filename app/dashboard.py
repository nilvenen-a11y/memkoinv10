from pathlib import Path
import sqlite3, yaml, pandas as pd, streamlit as st

BASE = Path(__file__).resolve().parents[1]
cfg = yaml.safe_load(open(BASE / "config/settings.yaml", encoding="utf-8"))
st.set_page_config(page_title="Memecoin AI Signals", layout="wide")
st.title("Memecoin AI Signal System")
st.caption("Bybit USDT Perpetual · Read-only · Signal-only · No order execution")

db_path = BASE / cfg["database_path"]
if not db_path.exists():
    st.info("No scanner database yet. Start `python -m app.scanner` in another terminal.")
    st.stop()

db = sqlite3.connect(db_path)
df = pd.read_sql_query("SELECT * FROM signals ORDER BY created_at DESC LIMIT 500", db)
if df.empty:
    st.warning("No qualifying signals yet. This is expected until symbols are configured and strict filters pass.")
    st.stop()

c1, c2, c3 = st.columns(3)
c1.metric("Signals stored", len(df))
c2.metric("LONG", int((df.side == "LONG").sum()))
c3.metric("SHORT", int((df.side == "SHORT").sum()))

min_score = st.slider("Minimum score", 85, 100, 85)
side = st.multiselect("Direction", ["LONG", "SHORT"], default=["LONG", "SHORT"])
view = df[(df.score >= min_score) & (df.side.isin(side))].copy()
view["created_at_parsed"] = pd.to_datetime(view["created_at"], utc=True, errors="coerce")
now = pd.Timestamp.now(tz="UTC")
view["age_minutes"] = ((now - view["created_at_parsed"]).dt.total_seconds() / 60).round(1)
view["freshness"] = view["age_minutes"].apply(
    lambda age: "FRESH" if pd.notna(age) and age <= 15 else "EXPIRED"
)
st.subheader("Qualified signals")
cols = ["created_at","symbol","side","score","entry","stop_loss","take_profit_1",
        "take_profit_2","risk_reward","turnover24h","spread_pct","rsi","volume_ratio"]
st.dataframe(view[cols], use_container_width=True, hide_index=True)
st.subheader("Signal explanation")
for _, r in view.head(20).iterrows():
    with st.expander(f'{r["symbol"]} · {r["side"]} · {r["score"]}/100 · {r["created_at"]}'):
        st.write(r["explanation"])
        st.json({k: (None if pd.isna(r[k]) else r[k]) for k in
                 ["entry","stop_loss","take_profit_1","take_profit_2","risk_reward",
                  "spread_pct","rsi","volume_ratio","atr_pct","funding_rate","oi_change_pct"]})
st.caption("Scores are heuristic rule-conformance scores, not probabilities. Stale signals must not be treated as current.")


st.divider()
st.subheader("Backtest reports")
report_dir = BASE / "data/backtests"
reports = sorted(report_dir.glob("report-*.json"), reverse=True) if report_dir.exists() else []
if not reports:
    st.caption("No historical backtests yet. Run: python -m app.backtest --days 180")
else:
    latest = __import__("json").loads(reports[0].read_text(encoding="utf-8"))
    st.write(f"Latest report: {reports[0].name}")
    st.json(latest.get("overall", {}))
    st.download_button("Download JSON report", reports[0].read_bytes(), file_name=reports[0].name)
    csv_path = reports[0].with_name(reports[0].name.replace("report-", "trades-").replace(".json", ".csv"))
    if csv_path.exists():
        st.download_button("Download trades CSV", csv_path.read_bytes(), file_name=csv_path.name)


st.divider()
st.subheader("Smart discovery review")
cache_path = BASE / "data/meme_candidates_cache.json"
universe_path = BASE / "config/meme_universe.yaml"
if cache_path.exists():
    import yaml
    cache = __import__("json").loads(cache_path.read_text(encoding="utf-8"))
    cfg_universe = yaml.safe_load(universe_path.read_text(encoding="utf-8")) or {}
    approved = set(cfg_universe.get("approved_base_coins", []))
    discovered = set(cache.get("candidate_base_coins", []))
    pending = sorted(discovered - approved)
    st.caption(f'Provider: {cache.get("provider","unknown")} · Candidate symbols: {len(discovered)} · Approved: {len(approved)}')
    if pending:
        st.write("Candidates requiring manual review:")
        st.code(", ".join(pending[:150]))
    else:
        st.caption("No unapproved candidates in the latest discovery cache.")
else:
    st.caption("Discovery cache is not available yet. Run the scanner to refresh candidates.")
