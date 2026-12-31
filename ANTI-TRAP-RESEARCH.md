# ANTI-TRAP research notes (v9)

This release extends the strict on-device filter with public Bybit market-data checks.

## Implemented checks
- Liquidity sweep/rejection from completed 5m candles (existing v8 logic).
- Open-interest change over the latest 5m samples (existing v8 logic).
- Order-book notional imbalance across the returned 50 levels (existing v8 logic).
- Recent-trade taker-side delta proxy from up to 100 public trades (new in v9).
- Bybit account long/short ratio over the 5m period (new in v9).

The strict gate fails closed: if any required market-data component is unavailable, the candidate is rejected rather than being presented as verified. This can materially reduce signal count and should be monitored.

## Important interpretation limits
- Recent-trade delta is a short-window proxy from the returned trade sample, not a full historical CVD series.
- Order-book depth is a snapshot. Displayed liquidity can be cancelled or spoofed; imbalance is not proof of intent.
- Open interest rising does not reveal whether new positions are long or short by itself.
- Account long/short ratio describes the API's account-ratio statistic; it is not a direct measure of institutional positions or all market exposure.
- A liquidity sweep heuristic can produce false positives, especially in thin meme markets.
- These checks are filters, not prediction guarantees. Validate using chronological out-of-sample backtests, realistic fees/slippage, and forward demo observation before relying on them.

## Official references
- Bybit market-data module: https://github.com/bybit-exchange/skills/blob/main/modules/market.md
- Order book REST: https://bybit-exchange.github.io/docs/v5/market/orderbook
- Recent public trades: https://bybit-exchange.github.io/docs/v5/market/recent-trade
- Open interest: https://bybit-exchange.github.io/docs/v5/market/open-interest
- Account long/short ratio: https://bybit-exchange.github.io/docs/v5/market/account-ratio
- Funding history: https://bybit-exchange.github.io/docs/v5/market/history-fund-rate
- Order book WebSocket: https://bybit-exchange.github.io/docs/v5/websocket/public/orderbook

## Build status
The source has been edited, but an Android/Gradle build has not been run in this environment. GitHub Actions must confirm compilation.
