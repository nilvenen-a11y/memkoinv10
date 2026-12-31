from __future__ import annotations
from pybit.unified_trading import HTTP

class BybitPublicClient:
    """Public market-data wrapper. No credentials and no trading/account methods."""
    def __init__(self):
        self.session = HTTP(testnet=False)

    def instruments(self):
        rows, cursor = [], None
        while True:
            params = {"category": "linear", "limit": 1000}
            if cursor:
                params["cursor"] = cursor
            result = self.session.get_instruments_info(**params)
            rows.extend(result.get("result", {}).get("list", []))
            cursor = result.get("result", {}).get("nextPageCursor")
            if not cursor:
                break
        return [
            x for x in rows
            if x.get("status") == "Trading"
            and x.get("quoteCoin") == "USDT"
            and x.get("settleCoin") == "USDT"
            and x.get("contractType") == "LinearPerpetual"
        ]

    def tickers(self):
        result = self.session.get_tickers(category="linear")
        return result.get("result", {}).get("list", [])

    def klines(self, symbol: str, interval: str, limit: int = 200):
        result = self.session.get_kline(
            category="linear", symbol=symbol, interval=interval, limit=limit
        )
        return result.get("result", {}).get("list", [])

    def orderbook(self, symbol: str, limit: int = 25):
        result = self.session.get_orderbook(
            category="linear", symbol=symbol, limit=limit
        )
        return result.get("result", {})
