from __future__ import annotations
import json, time, urllib.request, urllib.parse, logging
from pathlib import Path

LOG = logging.getLogger(__name__)
CACHE = Path("data/meme_candidates_cache.json")

def _get_json(url: str, timeout: int = 20):
    req = urllib.request.Request(url, headers={
        "User-Agent": "MemecoinAISignalPro/2.0",
        "Accept": "application/json"
    })
    with urllib.request.urlopen(req, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))

def fetch_coingecko_meme_symbols(category_slug="meme-token", max_candidates=300):
    """Fetch category members from CoinGecko public markets endpoint.
    CoinGecko symbols are only candidate labels; they are not treated as unique IDs.
    """
    params = urllib.parse.urlencode({
        "vs_currency": "usd",
        "category": category_slug,
        "order": "market_cap_desc",
        "per_page": min(max_candidates, 250),
        "page": 1,
        "sparkline": "false"
    })
    url = "https://api.coingecko.com/api/v3/coins/markets?" + params
    rows = _get_json(url)
    return sorted({
        str(row.get("symbol", "")).upper().strip()
        for row in rows
        if row.get("symbol") and row.get("market_cap") is not None
    })

def discover_base_coins(config: dict):
    approved = {x.upper() for x in config.get("approved_base_coins", [])}
    denied = {x.upper() for x in config.get("denied_base_coins", [])}
    discovery = config.get("discovery", {})
    if not discovery.get("enabled", False):
        return sorted(approved - denied), "manual"
    try:
        candidates = fetch_coingecko_meme_symbols(
            discovery.get("category_slug", "meme-token"),
            int(discovery.get("max_candidates", 300))
        )
        merged = sorted((set(candidates) | approved) - denied)
        CACHE.parent.mkdir(parents=True, exist_ok=True)
        CACHE.write_text(json.dumps({
            "updated_at": time.time(),
            "provider": "coingecko",
            "candidate_base_coins": candidates,
            "approved_base_coins": sorted(approved),
            "merged_base_coins": merged
        }, indent=2), encoding="utf-8")
        if discovery.get("require_manual_approval", True):
            return sorted(approved - denied), "coingecko_candidates_pending_approval"
        return merged, "coingecko_auto_candidates"
    except Exception as exc:
        LOG.warning("CoinGecko discovery unavailable; using approved list only: %s", exc)
        return sorted(approved - denied), "manual_fallback"

def match_bybit_symbols(instruments, base_coins, config):
    """Map candidate base coins to active Bybit USDT linear perpetual symbols."""
    approved_symbols = {x.upper() for x in config.get("approved_symbols", [])}
    denied_symbols = {x.upper() for x in config.get("denied_symbols", [])}
    bases = {x.upper() for x in base_coins}
    found = set()
    for item in instruments:
        symbol = str(item.get("symbol", "")).upper()
        base = str(item.get("baseCoin", "")).upper()
        if (item.get("status") == "Trading"
            and item.get("quoteCoin") == "USDT"
            and item.get("settleCoin") == "USDT"
            and item.get("contractType") == "LinearPerpetual"
            and (base in bases or symbol in approved_symbols)
            and symbol not in denied_symbols):
            found.add(symbol)
    found |= (approved_symbols - denied_symbols)
    return sorted(found)
