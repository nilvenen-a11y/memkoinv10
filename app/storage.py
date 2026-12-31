import sqlite3, json
from pathlib import Path

def connect(path):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(path)
    db.row_factory = sqlite3.Row
    db.execute("""CREATE TABLE IF NOT EXISTS signals (
        id INTEGER PRIMARY KEY AUTOINCREMENT, symbol TEXT, side TEXT, score INTEGER,
        entry REAL, stop_loss REAL, take_profit_1 REAL, take_profit_2 REAL,
        risk_reward REAL, price REAL, turnover24h REAL, spread_pct REAL, rsi REAL,
        volume_ratio REAL, atr_pct REAL, funding_rate REAL, oi_change_pct REAL,
        created_at TEXT, status TEXT, explanation TEXT
    )""")
    db.execute("""CREATE TABLE IF NOT EXISTS observations (
        symbol TEXT PRIMARY KEY, open_interest REAL, updated_at TEXT
    )""")
    db.commit()
    return db

def previous_oi(db, symbol):
    row = db.execute("SELECT open_interest FROM observations WHERE symbol=?", (symbol,)).fetchone()
    return float(row["open_interest"]) if row else None

def save_oi(db, symbol, oi, timestamp):
    db.execute("""INSERT INTO observations(symbol,open_interest,updated_at)
        VALUES(?,?,?) ON CONFLICT(symbol) DO UPDATE SET
        open_interest=excluded.open_interest, updated_at=excluded.updated_at""",
        (symbol, oi, timestamp))

def save_signal(db, s):
    # Avoid repeated identical alerts for the same symbol/side within 15 minutes.
    recent = db.execute("""SELECT id FROM signals WHERE symbol=? AND side=?
        AND datetime(created_at) >= datetime('now','-15 minutes')""",
        (s["symbol"], s["side"])).fetchone()
    if recent:
        return False
    cols = list(s.keys())
    db.execute(f"INSERT INTO signals ({','.join(cols)}) VALUES ({','.join('?' for _ in cols)})",
               [s[k] for k in cols])
    return True
