from __future__ import annotations
from datetime import datetime, timezone

def _last(df):
    if df.empty or len(df) < 60:
        return None
    row = df.iloc[-1]
    return row if row.notna().all() else None

def evaluate(symbol, ticker, df5, df15, df60, prev_oi, cfg, spread_pct):
    a, b, c = _last(df5), _last(df15), _last(df60)
    if a is None or b is None or c is None:
        return None
    price = float(a.close)
    turnover = float(ticker.get("turnover24h", 0) or 0)
    funding = float(ticker.get("fundingRate", 0) or 0)
    oi = float(ticker.get("openInterest", 0) or 0)
    oi_change = ((oi - prev_oi) / prev_oi * 100) if prev_oi and prev_oi > 0 else None
    atr_pct = float(a.atr_pct)
    if turnover < cfg["min_turnover_24h_usd"]:
        return None
    if spread_pct is None or spread_pct > cfg["max_spread_pct"]:
        return None
    if not (cfg["min_atr_pct"] <= atr_pct <= cfg["max_atr_pct"]):
        return None
    if abs(funding) > cfg["max_funding_rate_abs"]:
        return None

    long_checks = [
        price > float(b.ema50),
        float(a.ema9) > float(a.ema21),
        float(b.ema9) > float(b.ema21),
        float(c.close) > float(c.ema50),
        cfg["rsi_long_min"] <= float(a.rsi) <= cfg["rsi_long_max"],
        float(a.volume_ratio) >= 1.5,
        float(a.close) > float(a.vwap20),
        oi_change is not None and oi_change > 0,
    ]
    short_checks = [
        price < float(b.ema50),
        float(a.ema9) < float(a.ema21),
        float(b.ema9) < float(b.ema21),
        float(c.close) < float(c.ema50),
        cfg["rsi_short_min"] <= float(a.rsi) <= cfg["rsi_short_max"],
        float(a.volume_ratio) >= 1.5,
        float(a.close) < float(a.vwap20),
        oi_change is not None and oi_change > 0,
    ]
    side = "LONG" if sum(long_checks) > sum(short_checks) else "SHORT"
    checks = long_checks if side == "LONG" else short_checks
    score = round(sum(checks) / len(checks) * 100)
    if score < cfg["signal_threshold"] or sum(checks) < 7:
        return None

    # ATR-based illustrative levels; no orders are sent.
    stop_dist = max(float(a.atr) * 1.5, price * 0.003)
    entry = price
    if side == "LONG":
        stop, tp1, tp2 = entry - stop_dist, entry + stop_dist*2, entry + stop_dist*3
    else:
        stop, tp1, tp2 = entry + stop_dist, entry - stop_dist*2, entry - stop_dist*3
    rr = abs(tp1-entry) / max(abs(entry-stop), 1e-12)
    if rr < cfg["min_risk_reward"]:
        return None
    return {
        "symbol": symbol, "side": side, "score": score, "entry": entry,
        "stop_loss": stop, "take_profit_1": tp1, "take_profit_2": tp2,
        "risk_reward": rr, "price": price, "turnover24h": turnover,
        "spread_pct": spread_pct, "rsi": float(a.rsi),
        "volume_ratio": float(a.volume_ratio), "atr_pct": atr_pct,
        "funding_rate": funding, "oi_change_pct": oi_change,
        "created_at": datetime.now(timezone.utc).isoformat(),
        "status": "ACTIVE",
        "explanation": f"{sum(checks)}/8 rule checks passed; 5m trigger, 15m confirmation, 1h trend."
    }
