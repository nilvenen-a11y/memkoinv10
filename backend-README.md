# Memecoin AI Signal System v1.0

Read-only Bybit USDT perpetual market scanner and signal dashboard.

**Hard safety boundary:** this project contains no order-placement, account, wallet, position-management, or trading-key code. It uses public market data only. Do not add execution functionality to this signal-only deployment.

## What it does

- Fetches active `linear` instruments and public tickers from Bybit V5.
- Restricts analysis to an explicitly curated meme-coin universe (`config/meme_universe.yaml`).
- Ranks the universe by 24h turnover before requesting candles.
- Calculates EMA(9/21/50), RSI(14), MACD, ATR(14), VWAP proxy, volume ratio, spread and simple OI change.
- Emits LONG / SHORT candidates only when strict filters pass and the rule-based quality score is >= 85/100.
- Persists signals to SQLite and displays them in a Streamlit dashboard.
- Does not claim that a score is a calibrated probability of profit.

## Important limitation: “all meme coins”

Bybit does not expose a definitive `is_meme_coin` field for linear contracts. The scanner discovers all active USDT linear contracts, but the meme-coin subset must be curated in `config/meme_universe.yaml`. This avoids silently misclassifying unrelated tokens. Maintain that file as new listings appear.

## Requirements

- Python 3.11+
- Internet access to Bybit public market endpoints
- No API key required

## Install

```bash
python -m venv .venv
# macOS/Linux:
source .venv/bin/activate
# Windows PowerShell:
# .venv\Scripts\Activate.ps1

pip install -r requirements.txt
```

## Configure

Edit `config/settings.yaml` for liquidity, spread, scan interval and signal threshold.

Edit `config/meme_universe.yaml`:
```yaml
symbols:
  - DOGEUSDT
  - PEPEUSDT
  # Add only symbols you have verified are meme-coin perpetuals on Bybit.
```

The initial universe is intentionally empty: the app must not invent a meme classification.

## Run

Terminal 1 — scanner:
```bash
python -m app.scanner
```

Terminal 2 — dashboard:
```bash
streamlit run app/dashboard.py
```

Open the local URL printed by Streamlit (normally http://localhost:8501).

The scanner writes to `data/signals.db`. It refreshes every configured interval. The dashboard refreshes when the page is rerun.

## ChatGPT read-only API adapter

A minimal read-only FastAPI adapter is included in `api/read_api.py`. It exposes latest signals and symbol history only. It has no write routes.

Start it with:
```bash
# Set a long random token first:
export SIGNAL_API_TOKEN='replace-with-a-long-random-secret'
uvicorn api.read_api:app --host 127.0.0.1 --port 8000
```

For remote ChatGPT integration, deploy behind HTTPS, set `SIGNAL_API_TOKEN`, and use `openapi-chatgpt.yaml` as the starting schema for a supported ChatGPT Actions/API connection. Replace `https://YOUR_PUBLIC_HOST` with your deployment URL. Do not expose the local development server directly to the public internet.

## ChatGPT integration notes

The first release includes a local dashboard and a minimal authenticated read-only REST adapter. For a production MCP integration, a dedicated read-only MCP adapter can provide tools such as:
- `get_latest_signals`
- `get_signal_detail`
- `get_universe_status`
- `get_scanner_health`

Do not expose private keys, order endpoints, account endpoints, or write operations. ChatGPT cannot automatically read a local SQLite database; the service must be deployed to a reachable host and connected through a supported integration.

## Methodology and caveats

- 5m is the trigger timeframe; 15m is directional confirmation; 1h is a broad trend filter.
- Signals are rule-based candidates, not financial advice or a promise of returns.
- The displayed score is a heuristic rule-conformance score, not a probability.
- Open interest is sampled at the scanner cadence using the latest ticker field where available; a reliable OI trend needs stored time-series observations. The initial implementation stores observations and compares them with the prior scan.
- VWAP is approximated from candle typical price and volume; it is not exchange-provided session VWAP.
- Historical backtesting, walk-forward validation, funding/fee/slippage modelling, and calibration are required before relying on these signals.
- API rate limits and temporary Bybit outages can cause incomplete scans; scanner errors are logged and stale signals must not be treated as current.

## Project layout

```text
app/
  bybit_client.py     # Public Bybit V5 data only
  indicators.py       # Indicator calculations
  signal_engine.py    # Rule score and candidate generation
  storage.py          # SQLite persistence
  scanner.py          # Scheduled scan loop
  dashboard.py        # Read-only Streamlit UI
api/
  read_api.py         # Authenticated read-only API for ChatGPT Actions
config/
  settings.yaml
  meme_universe.yaml
data/
  signals.db           # Created on first run
```

## Safety review checklist

- [x] No API credentials required
- [x] No order placement methods
- [x] No account or wallet endpoints
- [x] No automated position management
- [ ] Add a curated and maintained meme-coin universe
- [ ] Backtest with realistic fees, funding and slippage
- [ ] Validate data freshness and API limits in deployment
- [ ] Add authentication before exposing dashboard publicly
