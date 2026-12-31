# Memecoin AI Signal Pro v2.0

Read-only Bybit memecoin futures signal system with native Android client, dynamic meme candidate discovery, historical backtesting, dashboard and authenticated read-only API.

## New v2 modules
- `app/smart_discovery.py`: CoinGecko meme-token candidate discovery, Bybit instrument matching, explicit approval/deny lists.
- `app/backtest.py`: historical 5m candle downloader, multi-timeframe rule simulation, next-bar entries, SL/TP simulation, fee/slippage assumptions, CSV trades and JSON metrics.
- `config/backtest.yaml`: configurable fee, slippage and holding assumptions.
- Dashboard and Android app display the latest backtest summary.
- Read-only API adds `/backtests/latest` and `/universe`.

## Run scanner
```bash
python -m app.scanner
```

## Run 180-day backtest
```bash
python -m app.backtest --days 180
```
Or selected symbols:
```bash
python -m app.backtest --days 180 --symbols DOGEUSDT PEPEUSDT SHIBUSDT
```

## Important limitations
- Discovery refreshes on startup and every configured `refresh_hours` interval. CoinGecko category symbols are candidate labels only. Symbol collisions and stale classifications are possible. `require_manual_approval: true` means external candidates are cached but not automatically promoted into the scan list. Approve verified assets in `config/meme_universe.yaml`.
- Backtesting currently uses historical OHLCV price/volume rules. It does not reconstruct historical order-book depth, funding, or open-interest snapshots, so it must not be interpreted as a full derivatives-market simulation.
- Backtest score uses seven price/volume checks; live score uses the additional OI confirmation when available. Thus historical and live scores are not perfectly identical. This is disclosed rather than fabricating historical OI.
- Higher-timeframe bars are aligned to their close timestamps, incomplete 15m/1h buckets are discarded, and the signal is only evaluated after the 5m candle closes to avoid look-ahead. Backtest fills at the next candle open, includes configurable fees and slippage, assumes stop loss first when stop and target touch in the same candle, and uses a maximum holding period.
- TP1/TP2 are treated as full-position exits in separate independent candidate simulations; there is no partial take-profit portfolio accounting yet.
- Overlapping signals may be counted independently. Portfolio-level concurrency, margin and exposure constraints are future work.
- Funding payments are not included. Replace fee assumptions with the actual Bybit fee tier.
- Historical availability is limited by Bybit endpoint retention and pagination/rate limits. Validate downloaded date range and candle completeness.
- The 85 score is a heuristic threshold, not a calibrated probability. Evaluate out-of-sample and walk-forward performance before relying on it.
- No trade execution methods or order endpoints are included.

- Aggregate drawdown is a chronological trade-sequence statistic, not a portfolio-level drawdown: overlapping positions, capital allocation, margin and concurrent exposure are not modelled.

### Signal quality and plain-language verdict (v4)
The Android app grades each qualified signal as STRONG / GOOD / WEAK using score, relative volume, RSI, 1h trend and 15m confirmation. Expanded cards include a plain-language explanation and a conservative verdict. This is an explainable on-device rules engine, not a connected LLM and not a probability forecast. No orders are placed.


## Фоновая работа и уведомления (v7)

При первом запуске Android запросит разрешение на уведомления (Android 13+). После запуска приложения включается foreground service `SignalMonitorService`: он показывает постоянное уведомление о работе сканера, проверяет Bybit примерно раз в минуту и отправляет отдельное уведомление о новом прошедшем фильтры сигнале. Нажмите на постоянное уведомление, чтобы открыть приложение.

Важно:
- Не нажимайте «Остановить» в системных настройках приложения и не используйте принудительную остановку: Android прекращает фоновую работу.
- Разрешите уведомления и отключите для приложения оптимизацию батареи, если производитель телефона агрессивно завершает фоновые процессы.
- Режим энергосбережения, отсутствие сети, ограничения производителя и перезагрузка телефона могут прервать мониторинг. После перезагрузки приложение нужно открыть снова.
- Это foreground service, а не гарантия работы 24/7. Android может ограничивать длительные фоновые задачи; поведение зависит от версии ОС и производителя.
- Уведомления создаются для новых сигналов, которые проходят тот же локальный алгоритм `SignalVm`. Сигнал не означает гарантию прибыли. Приложение не выставляет ордера.
