# MEMECOIN AI SIGNAL PRO Android 2.0 — автономный режим

## Что изменено
- Удалена зависимость Android-клиента от FastAPI, HTTPS URL и Bearer token.
- Приложение напрямую обращается к публичному Bybit V5 API (`api.bybit.com`).
- Загружает активные USDT linear perpetual инструменты и публичные тикеры.
- Проверяет curated список мем-токенов на наличие активной пары Bybit.
- Получает завершённые свечи 5m / 15m / 1h и рассчитывает EMA, RSI, ATR, VWAP и отношение объёма.
- Применяет фильтры ликвидности, спреда, funding и волатильности.
- Формирует только сигналы; торговых запросов/ключей/ордера в приложении нет.
- Настройки порога score и интервала обновления доступны в приложении.

## Установка/сборка
Откройте папку `android/` в Android Studio (JDK 17, Android SDK 35), дождитесь Gradle Sync и соберите `app` → `Build APK(s)`.
Либо используйте GitHub Actions workflow `.github/workflows/build-android.yml`.

## Важные ограничения
- Приложение работает без сервера и без API-ключа, но для получения котировок нужен интернет.
- Android может приостанавливать опрос, когда приложение находится в фоне или телефон экономит батарею. Для стабильного фонового мониторинга потребуется отдельный WorkManager/foreground-service режим с системным уведомлением.
- Автодискавери в этой версии основан на локальном curated списке тикеров, проверяемом по активным инструментам Bybit; это не полный автоматически обновляемый список CoinGecko. Добавляйте новые тикеры в `MEME_BASES` после проверки совпадения актива.
- «85/100» — технический score по 7 правилам, а не вероятность прибыльной сделки и не статистически откалиброванная уверенность.
- OI не включён в локальный score; это упрощённая 7-факторная версия. Funding и spread используются как фильтры.
- Это сигнальный инструмент, не инвестиционная рекомендация. Проверяйте уровни и ликвидность вручную.

## Оценка качества сигнала (v4)
- Каждая карточка показывает цветовой статус: СИЛЬНЫЙ (зелёный), ХОРОШИЙ (жёлтый), СЛАБЫЙ (красный).
- Простой вердикт: «МОЖНО РАССМАТРИВАТЬ», «ЖДАТЬ ПОДТВЕРЖДЕНИЯ» или «НЕ ВХОДИТЬ».
- Разбор учитывает score, относительный объём, RSI, направление 1h и подтверждение 15m.
- Нажмите на карточку, чтобы увидеть объяснение обычным языком и значения факторов.

## Важно об ИИ
В этой сборке используется локальный объяснимый алгоритм правил, а не подключённая большая языковая модель (ChatGPT/Gemini). Он работает без сервера, аккаунта и API-ключа, но не является «точным ИИ» и не гарантирует результат. Для настоящего облачного ИИ нужен защищённый сервер-посредник; хранить секретный API-ключ прямо в APK небезопасно. Локальная LLM на телефоне возможна только при поддержке устройства и существенно увеличит размер приложения.


## Цели движения цены (v6)
- TP1 задан на +3% от расчётной цены входа для LONG и -3% для SHORT.
- TP2 задан на +5% для LONG и -5% для SHORT. Это целевые изменения цены, а не гарантированная чистая доходность: комиссии, funding и проскальзывание уменьшают результат.
- Стоп рассчитывается по ATR. Сигнал пропускается, если ATR-стоп не позволяет сохранить минимум 2:1 потенциального вознаграждения к риску относительно TP1.
- Из-за этого число сигналов может уменьшиться; это намеренный фильтр, чтобы не выдавать сетапы с чрезмерно широким стопом.

## ANTI-TRAP AI v1.0 (strict mode)

The on-device scanner keeps the primary signal threshold at **85/100** and applies a strict anti-trap gate before publishing a signal:
- 5-minute liquidity sweep/rejection check against the previous 12 completed candles;
- Bybit open-interest change check over the latest two 5-minute observations;
- Bybit top-50 order-book notional imbalance check;
- missing OI or order-book data fails closed (candidate is not published).

A detected adverse condition blocks the candidate even if its indicator score is 100/100. This is a deterministic rules engine, not an AI/LLM and not proof of manipulation or future price direction. Order-book depth is a snapshot and can change quickly; OI is not directional by itself. Validate thresholds with historical and paper-trading tests before relying on alerts.


## v9 ANTI-TRAP research additions
See [ANTI-TRAP-RESEARCH.md](ANTI-TRAP-RESEARCH.md) for implemented checks, official Bybit API references, and limitations. The strict gate now checks recent-trade delta and account long/short ratio in addition to the v8 checks.


## Автоматическая сборка APK через GitHub Actions

В репозитории уже добавлен workflow `.github/workflows/build-android.yml`.
После загрузки файлов в ветку `main` откройте вкладку **Actions** и дождитесь
завершения задания **Build MEMECOIN AI Android APK**. APK будет доступен в
разделе **Artifacts** как `memecoin-ai-signal-pro-debug-apk`.
