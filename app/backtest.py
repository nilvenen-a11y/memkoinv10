from __future__ import annotations
import argparse, json, logging, time
from datetime import datetime, timezone
from pathlib import Path
import pandas as pd
import yaml
from app.bybit_client import BybitPublicClient
from app.indicators import candles_to_df, enrich

LOG = logging.getLogger("backtest")

def fetch_history(client, symbol, interval="5", days=180, limit=1000):
    """Fetch candles using Bybit start/end pagination, deduplicate and sort."""
    end_ms = int(time.time() * 1000)
    start_ms = end_ms - days * 86400 * 1000
    interval_ms = {"1":60_000,"3":180_000,"5":300_000,"15":900_000,
                   "30":1_800_000,"60":3_600_000,"120":7_200_000,
                   "240":14_400_000,"360":21_600_000,"720":43_200_000,
                   "D":86_400_000}.get(str(interval), 300_000)
    cursor = start_ms
    all_rows = []
    while cursor < end_ms:
        # Chunk the requested window so the API cannot repeatedly return only
        # the newest page for a very long date range.
        chunk_end = min(end_ms, cursor + interval_ms * (limit - 1))
        result = client.session.get_kline(
            category="linear", symbol=symbol, interval=interval,
            start=cursor, end=chunk_end, limit=limit
        )
        rows = result.get("result", {}).get("list", [])
        if rows:
            all_rows.extend(rows)
        if chunk_end <= cursor:
            break
        cursor = chunk_end + 1
        time.sleep(0.12)
    df = candles_to_df(all_rows)
    if df.empty:
        return df
    df = df[(df.start >= start_ms) & (df.start < end_ms)].drop_duplicates("start")
    return df.sort_values("start").reset_index(drop=True)

def _prepare_frames(df5):
    """Build 15m and 1h bars from 5m data without using future bars."""
    x = df5.copy()
    x["dt"] = pd.to_datetime(x.start, unit="ms", utc=True)
    x = x.set_index("dt")
    # Source timestamps are candle OPEN times. Build left-closed bins and stamp
    # each aggregate at its CLOSE time to prevent higher-timeframe look-ahead.
    aggregation = {
        "open":("open","first"), "high":("high","max"),
        "low":("low","min"), "close":("close","last"),
        "volume":("volume","sum"), "turnover":("turnover","sum"),
        "bar_count":("close","count")
    }
    df15 = x.resample("15min", label="left", closed="left").agg(**aggregation).dropna().reset_index()
    df60 = x.resample("60min", label="left", closed="left").agg(**aggregation).dropna().reset_index()
    # Discard partial higher-timeframe bars at the data-window edges and gaps.
    df15 = df15[df15.bar_count == 3].copy()
    df60 = df60[df60.bar_count == 12].copy()
    df15["start"] = (df15["dt"].astype("int64") // 1_000_000) + 15*60*1000
    df60["start"] = (df60["dt"].astype("int64") // 1_000_000) + 60*60*1000
    df5 = x.reset_index()
    df5["start"] = (df5["dt"].astype("int64") // 1_000_000)
    return enrich(df5), enrich(df15.drop(columns=["dt"])), enrich(df60.drop(columns=["dt"]))

def _aligned_row(frame, timestamp):
    eligible = frame[frame["start"] <= timestamp]
    return eligible.iloc[-1] if not eligible.empty else None

def _rule_score(r5, r15, r60, side):
    # Historical mode uses seven price/volume conditions. OI is not backfilled
    # because doing so with sparse snapshots could introduce false precision.
    if side == "LONG":
        checks = [
            r5.close > r15.ema50,
            r5.ema9 > r5.ema21,
            r15.ema9 > r15.ema21,
            r60.close > r60.ema50,
            52 <= r5.rsi <= 72,
            r5.volume_ratio >= 1.5,
            r5.close > r5.vwap20
        ]
    else:
        checks = [
            r5.close < r15.ema50,
            r5.ema9 < r5.ema21,
            r15.ema9 < r15.ema21,
            r60.close < r60.ema50,
            28 <= r5.rsi <= 48,
            r5.volume_ratio >= 1.5,
            r5.close < r5.vwap20
        ]
    return round(sum(bool(x) for x in checks) / len(checks) * 100), sum(bool(x) for x in checks)

def generate_historical_signals(df5, cfg):
    f5, f15, f60 = _prepare_frames(df5)
    signals = []
    # Iterate only after all indicators exist; signal is generated at bar close.
    for i in range(60, len(f5)-1):
        r5 = f5.iloc[i]
        # Signal is evaluated after this 5m candle closes.
        t = int(r5.start) + 5*60*1000
        r15, r60 = _aligned_row(f15, t), _aligned_row(f60, t)
        if r15 is None or r60 is None:
            continue
        if any(pd.isna(r5.get(k)) for k in ["ema9","ema21","ema50","rsi","atr","atr_pct","vwap20","volume_ratio"]):
            continue
        if any(pd.isna(r.get(k)) for r in [r15,r60] for k in ["ema9","ema21","ema50"]):
            continue
        if not (cfg["min_atr_pct"] <= float(r5.atr_pct) <= cfg["max_atr_pct"]):
            continue
        if float(r5.volume_ratio) < 1.5:
            continue
        long_score, long_pass = _rule_score(r5,r15,r60,"LONG")
        short_score, short_pass = _rule_score(r5,r15,r60,"SHORT")
        side, score, passed = ("LONG",long_score,long_pass) if long_score >= short_score else ("SHORT",short_score,short_pass)
        if score < cfg["signal_threshold"] or passed < 6:
            continue
        entry_bar = f5.iloc[i+1]
        entry = float(entry_bar.open)
        atr = float(r5.atr)
        stop_dist = max(atr*1.5, entry*0.003)
        if side == "LONG":
            stop, tp1, tp2 = entry-stop_dist, entry+2*stop_dist, entry+3*stop_dist
        else:
            stop, tp1, tp2 = entry+stop_dist, entry-2*stop_dist, entry-3*stop_dist
        signals.append({
            "signal_time": int(t), "entry_time": int(entry_bar.start),
            "side": side, "score": score, "entry": entry, "stop": stop,
            "tp1": tp1, "tp2": tp2, "atr_pct": float(r5.atr_pct)
        })
    return signals, f5

def simulate_trades(symbol, signals, candles, cfg):
    trades = []
    fee = float(cfg["fee_per_side_pct"]) / 100
    slip = float(cfg["slippage_per_side_pct"]) / 100
    max_hold = int(cfg["max_holding_bars"])
    for sig in signals:
        future = candles[candles.start >= sig["entry_time"]].head(max_hold)
        if future.empty:
            continue
        side = sig["side"]
        entry_raw = sig["entry"]
        entry_fill = entry_raw * (1 + slip if side == "LONG" else 1 - slip)
        exit_price, reason, exit_time = None, "TIME_EXIT", int(future.iloc[-1].start)
        for _, bar in future.iterrows():
            hi, lo = float(bar.high), float(bar.low)
            if side == "LONG":
                hit_sl, hit_tp2, hit_tp1 = lo <= sig["stop"], hi >= sig["tp2"], hi >= sig["tp1"]
            else:
                hit_sl, hit_tp2, hit_tp1 = hi >= sig["stop"], lo <= sig["tp2"], lo <= sig["tp1"]
            # Conservative same-bar handling: stop wins if both stop and target touched.
            if hit_sl:
                exit_price, reason, exit_time = sig["stop"], "STOP_LOSS", int(bar.start)
                break
            if hit_tp2:
                exit_price, reason, exit_time = sig["tp2"], "TAKE_PROFIT_2", int(bar.start)
                break
            if hit_tp1:
                exit_price, reason, exit_time = sig["tp1"], "TAKE_PROFIT_1", int(bar.start)
                break
        if exit_price is None:
            exit_price = float(future.iloc[-1].close)
        exit_fill = exit_price * (1 - slip if side == "LONG" else 1 + slip)
        gross = ((exit_fill-entry_fill)/entry_fill if side == "LONG"
                 else (entry_fill-exit_fill)/entry_fill)
        net = gross - 2*fee
        trades.append({
            "symbol": symbol, "side": side, "score": sig["score"],
            "signal_time": datetime.fromtimestamp(sig["signal_time"]/1000,tz=timezone.utc).isoformat(),
            "entry_time": datetime.fromtimestamp(sig["entry_time"]/1000,tz=timezone.utc).isoformat(),
            "exit_time": datetime.fromtimestamp(exit_time/1000,tz=timezone.utc).isoformat(),
            "entry": entry_fill, "exit": exit_fill, "exit_reason": reason,
            "net_return_pct": net*100
        })
    return trades

def summarize(trades):
    if not trades:
        return {"trades":0,"win_rate_pct":0,"net_return_pct_sum":0,"profit_factor":0,"max_drawdown_pct":0,"expectancy_pct":0}
    d = pd.DataFrame(trades)
    rets = d.net_return_pct.astype(float)
    wins, losses = rets[rets>0], rets[rets<0]
    equity = (1 + rets/100).cumprod()
    peak = equity.cummax()
    dd = (equity/peak - 1)*100
    gross_win, gross_loss = wins.sum(), abs(losses.sum())
    return {
        "trades": int(len(d)),
        "win_rate_pct": round(float((rets>0).mean()*100),2),
        "net_return_pct_sum": round(float(rets.sum()),2),
        "profit_factor": round(float(gross_win/gross_loss),3) if gross_loss else None,
        "max_drawdown_pct": round(float(dd.min()),2),
        "expectancy_pct": round(float(rets.mean()),3),
        "avg_win_pct": round(float(wins.mean()),3) if len(wins) else 0,
        "avg_loss_pct": round(float(losses.mean()),3) if len(losses) else 0
    }

def run_backtest(symbols, days=180):
    cfg = yaml.safe_load(open(Path("config/settings.yaml"),encoding="utf-8"))
    bt = yaml.safe_load(open(Path("config/backtest.yaml"),encoding="utf-8"))
    cfg.update(bt)
    client = BybitPublicClient()
    all_trades, reports = [], {}
    for symbol in symbols:
        LOG.info("Downloading %s history for %s days",symbol,days)
        try:
            df = fetch_history(client,symbol,"5",days,int(bt["history_page_limit"]))
            if len(df) < 500:
                reports[symbol] = {"error":"Insufficient history","bars":len(df)}
                continue
            signals, candles = generate_historical_signals(df,cfg)
            trades = simulate_trades(symbol,signals,candles,cfg)
            all_trades.extend(trades)
            reports[symbol] = {"bars":len(df),**summarize(trades)}
        except Exception as exc:
            LOG.exception("Backtest failed for %s",symbol)
            reports[symbol] = {"error":str(exc)}
    # Sort aggregate trade events chronologically for a consistent trade-sequence
    # equity curve. This is not a portfolio-concurrency or margin simulation.
    all_trades.sort(key=lambda trade: trade["entry_time"])
    out=Path("data/backtests"); out.mkdir(parents=True,exist_ok=True)
    stamp=datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    pd.DataFrame(all_trades).to_csv(out/f"trades-{stamp}.csv",index=False)
    result={"created_at":datetime.now(timezone.utc).isoformat(),"days":days,
            "threshold":cfg["signal_threshold"],"assumptions":bt,
            "overall":summarize(all_trades),"symbols":reports}
    (out/f"report-{stamp}.json").write_text(json.dumps(result,indent=2),encoding="utf-8")
    print(json.dumps(result,indent=2))
    return result

if __name__=="__main__":
    logging.basicConfig(level=logging.INFO)
    parser=argparse.ArgumentParser()
    parser.add_argument("--days",type=int,default=180)
    parser.add_argument("--symbols",nargs="*",default=None)
    args=parser.parse_args()
    if args.symbols:
        symbols=args.symbols
    else:
        uni=yaml.safe_load(open("config/meme_universe.yaml",encoding="utf-8"))
        symbols=uni.get("approved_symbols",[])
        # fallback: map approved base coins to Bybit symbols
        if not symbols:
            symbols=[x+"USDT" for x in uni.get("approved_base_coins",[])]
    run_backtest(symbols,args.days)
