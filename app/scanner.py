from __future__ import annotations
import time, yaml, logging, os
from pathlib import Path
from app.bybit_client import BybitPublicClient
from app.indicators import candles_to_df, enrich
from app.signal_engine import evaluate
from app.storage import connect, previous_oi, save_oi, save_signal
from app.smart_discovery import discover_base_coins, match_bybit_symbols

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
BASE = Path(__file__).resolve().parents[1]

def load_yaml(name):
    with open(BASE / "config" / name, encoding="utf-8") as f:
        return yaml.safe_load(f)

def run_once(client, db, cfg, symbols):
    instruments = {x["symbol"]: x for x in client.instruments()}
    tickers = {x["symbol"]: x for x in client.tickers()}
    valid = [s for s in symbols if s in instruments and s in tickers]
    valid.sort(key=lambda s: float(tickers[s].get("turnover24h", 0) or 0), reverse=True)
    valid = [s for s in valid if float(tickers[s].get("turnover24h", 0) or 0) >= cfg["min_turnover_24h_usd"]]
    valid = valid[:cfg["max_symbols_per_scan"]]
    logging.info("Scanning %d curated meme contracts", len(valid))

    for symbol in valid:
        try:
            ticker = tickers[symbol]
            bid, ask = float(ticker.get("bid1Price", 0) or 0), float(ticker.get("ask1Price", 0) or 0)
            spread = ((ask-bid)/((ask+bid)/2)*100) if bid > 0 and ask > 0 else None
            frames = {}
            for interval in [cfg["trigger_interval"], cfg["confirmation_interval"], cfg["trend_interval"]]:
                frames[interval] = enrich(candles_to_df(client.klines(symbol, interval, cfg["kline_limit"])))
            oi = float(ticker.get("openInterest", 0) or 0)
            old_oi = previous_oi(db, symbol)
            sig = evaluate(symbol, ticker, frames["5"], frames["15"], frames["60"],
                           old_oi, cfg, spread)
            from datetime import datetime, timezone
            save_oi(db, symbol, oi, datetime.now(timezone.utc).isoformat())
            if sig and save_signal(db, sig):
                logging.info("NEW SIGNAL %s %s score=%s", symbol, sig["side"], sig["score"])
            db.commit()
            time.sleep(0.12)
        except Exception:
            logging.exception("Symbol scan failed: %s", symbol)

def main():
    cfg, universe = load_yaml("settings.yaml"), load_yaml("meme_universe.yaml")
    cfg["database_path"] = os.getenv("SIGNALS_DB_PATH", cfg["database_path"])
    client, db = BybitPublicClient(), connect(cfg["database_path"])
    refresh_hours = max(1, int(universe.get("discovery", {}).get("refresh_hours", 24)))
    last_discovery = 0.0
    symbols = []
    while True:
        start = time.time()
        try:
            if not symbols or time.time() - last_discovery >= refresh_hours * 3600:
                base_coins, discovery_mode = discover_base_coins(universe)
                instruments = client.instruments()
                symbols = match_bybit_symbols(instruments, base_coins, universe)
                last_discovery = time.time()
                logging.info("Discovery mode=%s; matched %d Bybit symbols", discovery_mode, len(symbols))
                if not symbols:
                    logging.warning("No approved meme symbols matched active Bybit USDT perpetuals.")
            run_once(client, db, cfg, symbols)
        except Exception:
            logging.exception("Scan cycle failed")
        time.sleep(max(1, cfg["scan_interval_seconds"] - (time.time()-start)))

if __name__ == "__main__":
    main()
