from __future__ import annotations
import os, sqlite3, json
from pathlib import Path
from fastapi import FastAPI, Header, HTTPException, Query

BASE = Path(__file__).resolve().parents[1]
DB_PATH = Path(os.getenv("SIGNALS_DB_PATH", BASE / "data/signals.db"))
TOKEN = os.getenv("SIGNAL_API_TOKEN", "")

app = FastAPI(
    title="Memecoin AI Signal API",
    version="1.0.0",
    description="Read-only signal endpoints. No trading, account, wallet, or order operations."
)

def authorize(authorization: str | None):
    # Require a token before exposing this API beyond localhost.
    if not TOKEN:
        raise HTTPException(503, "Set SIGNAL_API_TOKEN before using the API.")
    if authorization != f"Bearer {TOKEN}":
        raise HTTPException(401, "Unauthorized")

def query(sql, args=()):
    if not DB_PATH.exists():
        return []
    con = sqlite3.connect(DB_PATH)
    con.row_factory = sqlite3.Row
    try:
        return [dict(x) for x in con.execute(sql, args).fetchall()]
    finally:
        con.close()

@app.get("/health")
def health():
    return {"status": "ok", "database_exists": DB_PATH.exists(), "mode": "read-only"}

@app.get("/signals/latest")
def latest_signals(
    limit: int = Query(50, ge=1, le=200),
    min_score: int = Query(85, ge=0, le=100),
    authorization: str | None = Header(default=None)
):
    authorize(authorization)
    return query(
        "SELECT * FROM signals WHERE score >= ? ORDER BY created_at DESC LIMIT ?",
        (min_score, limit)
    )

@app.get("/signals/{symbol}")
def signal_history(
    symbol: str,
    limit: int = Query(20, ge=1, le=100),
    authorization: str | None = Header(default=None)
):
    authorize(authorization)
    return query(
        "SELECT * FROM signals WHERE symbol=? ORDER BY created_at DESC LIMIT ?",
        (symbol.upper(), limit)
    )


@app.get("/universe")
def universe_status(authorization: str | None = Header(default=None)):
    authorize(authorization)
    import yaml
    config_path = BASE / "config/meme_universe.yaml"
    cfg = yaml.safe_load(config_path.read_text(encoding="utf-8")) or {}
    cache_path = BASE / "data/meme_candidates_cache.json"
    cache = json.loads(cache_path.read_text(encoding="utf-8")) if cache_path.exists() else {}
    return {
        "approved_base_coins": cfg.get("approved_base_coins", []),
        "approved_symbols": cfg.get("approved_symbols", []),
        "latest_discovery_cache": cache
    }


@app.get("/backtests/latest")
def latest_backtest(authorization: str | None = Header(default=None)):
    authorize(authorization)
    from pathlib import Path
    reports = sorted((BASE / "data/backtests").glob("report-*.json"), reverse=True)
    if not reports:
        return {"available": False, "message": "No backtest report yet"}
    return {"available": True, "report": json.loads(reports[0].read_text(encoding="utf-8"))}
