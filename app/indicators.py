from __future__ import annotations
import numpy as np
import pandas as pd

def candles_to_df(rows):
    # Bybit returns newest candle first. Exclude the currently-forming candle.
    if not rows:
        return pd.DataFrame()
    df = pd.DataFrame(rows, columns=[
        "start", "open", "high", "low", "close", "volume", "turnover"
    ])
    for c in ["open", "high", "low", "close", "volume", "turnover"]:
        df[c] = pd.to_numeric(df[c], errors="coerce")
    df["start"] = pd.to_numeric(df["start"], errors="coerce")
    df = df.sort_values("start").dropna().reset_index(drop=True)
    if len(df) > 1:
        df = df.iloc[:-1].copy()
    return df

def enrich(df):
    if df.empty or len(df) < 60:
        return df
    c, h, l, v = df.close, df.high, df.low, df.volume
    df["ema9"] = c.ewm(span=9, adjust=False).mean()
    df["ema21"] = c.ewm(span=21, adjust=False).mean()
    df["ema50"] = c.ewm(span=50, adjust=False).mean()
    delta = c.diff()
    gain = delta.clip(lower=0).ewm(alpha=1/14, adjust=False).mean()
    loss = (-delta.clip(upper=0)).ewm(alpha=1/14, adjust=False).mean()
    rs = gain / loss.replace(0, np.nan)
    df["rsi"] = 100 - (100 / (1 + rs))
    ema12 = c.ewm(span=12, adjust=False).mean()
    ema26 = c.ewm(span=26, adjust=False).mean()
    df["macd"] = ema12 - ema26
    df["macd_signal"] = df.macd.ewm(span=9, adjust=False).mean()
    prev = c.shift(1)
    tr = pd.concat([(h-l), (h-prev).abs(), (l-prev).abs()], axis=1).max(axis=1)
    df["atr"] = tr.rolling(14).mean()
    df["atr_pct"] = df.atr / c * 100
    typical = (h + l + c) / 3
    vol_sum = v.rolling(20).sum()
    df["vwap20"] = (typical * v).rolling(20).sum() / vol_sum.replace(0, np.nan)
    df["volume_ratio"] = v / v.rolling(20).mean().replace(0, np.nan)
    return df
