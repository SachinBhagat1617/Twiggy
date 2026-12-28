"""Exercise declining and completing an over-budget checkout in the local simulator."""

import argparse
import asyncio
from pathlib import Path
from urllib.parse import urlsplit

from .run import DATASET, load_catalogue, origin, read_json, run_case


async def verify(args):
    case = next(entry for entry in read_json(DATASET / "intents.json")
                if entry["expect"].get("asks_again_above_2000"))
    catalogue, restaurants, points = load_catalogue(DATASET, args.demo_catalogue)
    passed = True
    for decision in ("decline", "approve"):
        result = await run_case(case, args.base_url, args.gateway_url, points, catalogue, restaurants,
                                rates=None, timeout=args.timeout, require_gemini=True, checkout_decision=decision)
        check = result["checks"].get(f"checkout_{decision}")
        success = (result["status"] == "passed" and check and check["status"] == "passed"
                   and result["account_deleted"] is True)
        passed = passed and bool(success)
        if success:
            print(f"[PASS] {check['reason']} The test account was deleted.")
        else:
            pending = " ".join(value["reason"] for value in result["checks"].values()
                                if value["status"] != "passed")
            reason = result.get("error") or pending or "Could not verify checkout and test account cleanup."
            print(f"[FAIL] {decision}: {reason}")
    return 0 if passed else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", type=origin, default="http://127.0.0.1:8000")
    parser.add_argument("--gateway-url", type=origin, default="http://127.0.0.1:8080")
    parser.add_argument("--demo-catalogue", type=Path, default=DATASET.parent / "twiggy_demo_fixture")
    parser.add_argument("--timeout", type=int, default=90)
    args = parser.parse_args()
    if any(urlsplit(url).hostname not in {"127.0.0.1", "localhost", "::1"}
           for url in (args.base_url, args.gateway_url)):
        parser.error("Checkout completion is only available on the local simulator.")
    if args.timeout < 1:
        parser.error("--timeout must be positive")
    return asyncio.run(verify(args))


if __name__ == "__main__":
    raise SystemExit(main())
