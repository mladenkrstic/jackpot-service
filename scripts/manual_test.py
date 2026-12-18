#!/usr/bin/env python3
"""Exercise a running demo through HTTP only. Uses Python 3's standard library."""

import argparse
import json
import sys
import time
from decimal import Decimal
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def request(base, path, method="GET", body=None, timeout=10):
    headers = {"Content-Type": "application/json"} if body else {}
    req = Request(base + path, method=method, data=body, headers=headers)
    try:
        response = urlopen(req, timeout=timeout)
    except HTTPError as error:
        response = error
    with response:
        return response.status, response.read().decode("utf-8")


def post(base, path, body=None, timeout=10):
    status, text = request(base, path, "POST", body, timeout)
    print(f"POST {path} -> {status} {text}")
    return status, json.loads(text, parse_float=Decimal)


def evaluate(base, bet_id):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        remaining = deadline - time.monotonic()
        status, result = post(base, f"/bets/{bet_id}/evaluation", timeout=max(0.1, remaining))
        if status == 200:
            return result
        require(status == 404 and result.get("code") == "NO_CONTRIBUTION",
                f"Unexpected evaluation response for {bet_id}")
        time.sleep(0.2)
    raise RuntimeError(f"Contribution for {bet_id} still missing after 20 seconds")


def exercise(base):
    status, ui = request(base, "/swagger-ui/index.html")
    require(status == 200 and "swagger-ui" in ui.lower(), "Swagger UI is unavailable")
    status, config = request(base, "/v3/api-docs/swagger-config")
    require(status == 200 and json.loads(config).get("url") == "/jackpot.yaml",
            "Swagger UI must use the checked-in contract")
    status, spec = request(base, "/jackpot.yaml")
    require(status == 200 and "/bets:" in spec and "/bets/{betId}/evaluation:" in spec,
            "The OpenAPI contract is missing an operation")
    print("Swagger UI serves the submission and evaluation contract")

    prefix = uuid4().hex[:12]
    for label, pool, stake, payout in [
        ("win", "always-win", 20, "1001.00"),
        ("reset", "always-win", 100, "1005.00"),
        ("loss", "always-lose", 20, None),
        ("invalid", "always-win", 0, None),
    ]:
        bet_id = f"{prefix}-{label}"
        body = json.dumps({"betId": bet_id, "userId": "demo", "jackpotId": pool,
                           "betAmount": stake}).encode("utf-8")
        status, response = post(base, "/bets", body)
        if label == "invalid":
            require(status == 400 and response.get("code") == "INVALID_REQUEST",
                    "Zero stake was not rejected")
            continue
        require(status == 202 and response == {"betId": bet_id}, f"Submission failed for {bet_id}")
        expected = {"betId": bet_id, "won": payout is not None}
        if payout is not None:
            expected["rewardAmount"] = Decimal(payout)
        result = evaluate(base, bet_id)
        require(result == expected and result["won"] is expected["won"], f"Expected {expected}")
        status, replay = post(base, f"/bets/{bet_id}/evaluation")
        require(status == 200 and replay == result, f"Replay changed for {bet_id}")
    print("PASS: full payout, reset, loss, replay and invalid stake")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    args = parser.parse_args()
    try:
        exercise(args.base_url.rstrip("/"))
    except (OSError, URLError, ValueError, RuntimeError) as failure:
        sys.exit(f"FAIL: {failure}")
