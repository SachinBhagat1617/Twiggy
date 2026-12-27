import argparse
import asyncio
import json
import math
import secrets
import statistics
import time
from collections import Counter, defaultdict
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

import httpx

from .availability import organiser_catalogue_request
from .scoring import high_value_preview, score_intent, signed_confirmations


DATASET = Path(__file__).resolve().parents[2] / "data" / "twiggy_genie_v1"
REPORT = Path(__file__).resolve().parent / "results" / "genie-local.json"
DEFAULT_BUDGET = 500


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def add_catalogue_rows(original, new_rows, kind):
    for row in new_rows:
        if row["id"] in original:
            raise SystemExit(f"The demo fixture reuses a {kind} ID: {row['id']}.")
        original[row["id"]] = row


def city_points(restaurants):
    cities = defaultdict(list)
    for restaurant in restaurants:
        cities[restaurant["city"]].append((restaurant["lat"], restaurant["lng"]))
    return {city: tuple(round(statistics.mean(axis), 6) for axis in zip(*points))
            for city, points in cities.items()}


def origin(value):
    try:
        url = urlsplit(value)
        local = url.hostname in {"127.0.0.1", "localhost", "::1"}
        if (not url.hostname or url.username is not None or url.password is not None
                or url.path not in ("", "/") or url.query or url.fragment
                or not (url.scheme == "https" or (local and url.scheme == "http"))):
            raise ValueError
    except ValueError as exc:
        raise argparse.ArgumentTypeError("Use an HTTPS origin, or HTTP on localhost, with no path or credentials.") from exc
    return value.rstrip("/")


async def chat_events(client, headers, message, timeout, pending_confirmation=None):
    events = []
    body = {"message": message, "reportUsage": True}
    if pending_confirmation:
        body["pendingConfirmation"] = pending_confirmation
    async with asyncio.timeout(timeout):
        async with client.stream("POST", "/genie/chat", headers={**headers, "Accept": "text/event-stream"},
                                 json=body) as response:
            response.raise_for_status()
            if not response.headers.get("content-type", "").startswith("text/event-stream"):
                raise ValueError("Expected Genie SSE")
            async for line in response.aiter_lines():
                if line.startswith("data: "):
                    events.append(json.loads(line[6:]))
    if not events:
        raise ValueError("Empty Genie stream")
    return events


def stream_summary(events, rates):
    usage = next((event for event in reversed(events) if event.get("type") == "usage"), None)
    counts = None
    cost = None
    if usage:
        counts = {name: usage.get(name) for name in
                  ("inputTokens", "outputTokens", "cachedInputTokens", "complete", "modelCalls")}
        if rates and counts["complete"] is True:
            input_tokens, output_tokens, cached = (counts[name] for name in
                                                    ("inputTokens", "outputTokens", "cachedInputTokens"))
            cost = ((input_tokens - cached) * rates[0] + output_tokens * rates[1] + cached * rates[2]) / 1_000_000
    tools = [event["name"] for event in events if event.get("type") == "tool_call"]
    return {
        "tool_calls": tools,
        "usage": counts,
        "estimated_usd": cost,
        "gemini_reply": any(event.get("type") == "text" and event.get("source") == "gemini"
                            and event.get("text") for event in events),
        "reply": "".join(event.get("text", "") for event in events if event.get("type") == "text")[:2000],
        "chat_errors": [event.get("message", "")[:300] for event in events if event.get("type") == "error"],
        "preview_returned": any(event.get("type") == "confirmation" and event.get("confirmation") for event in events),
        "catalogue_outcomes": [event for event in events if event.get("type") == "catalogue_outcome"],
        "shown_dishes": [
            {key: dish.get(key) for key in ("dishId", "restaurantId", "price", "etaMinutes")}
            for event in events if event.get("type") == "catalogue"
            for dish in event.get("dishes", [])
        ],
    }


async def check_checkout_decision(client, headers, decision, second_confirmation, cart, timeout):
    message = {"approve": "yes", "decline": "no"}[decision]
    events = await chat_events(client, headers, message, timeout, pending_confirmation=second_confirmation)
    orders = (await client.get("/genie/orders", headers=headers)).raise_for_status().json()
    current_cart = (await client.get("/genie/cart", headers=headers)).raise_for_status().json()
    announced = [event["order"] for event in events if event["type"] == "order" and event.get("order")]
    placement_calls = [event for event in events if event["type"] == "tool_call" and event.get("name") == "place_order"]
    if decision == "decline":
        cleared = any(event["type"] == "confirmation" and event.get("confirmation") is None for event in events)
        success = (cleared and not announced and not orders and not placement_calls
                   and current_cart.get("items") == cart.get("items") and current_cart.get("total") == cart.get("total"))
        reason = "Declining the second confirmation kept the cart and created no order."
    else:
        success = (
            len(announced) == len(orders) == len(placement_calls) == 1 and not current_cart.get("items")
            and announced[0].get("orderId") == orders[0].get("orderId")
            and orders[0].get("total") == cart.get("total")
            and orders[0].get("items") == cart.get("items")
            and (placement_calls[0].get("args") or {}).get("confirmation_id") == second_confirmation["id"]
        )
        reason = "The second approval placed exactly one simulated order for the reviewed total."
    return {"status": "passed" if success else "failed", "reason": reason if success else
            f"The simulator produced unexpected cart, order, or approval evidence for {decision}."}


async def run_case(case, app_url, gateway_url, points, catalogue, restaurants, rates, timeout, require_gemini,
                   checkout_decision=None):
    profile = {"budget": DEFAULT_BUDGET, **case["profile"]}
    case = {**case, "profile": profile}
    result = {"id": case["id"], "prompt": case["text"], "profile": profile, "status": "error",
              "checks": {}, "constraint_violations": [], "account_deleted": None}
    if profile["city"] not in points:
        result["error"] = "Dataset has no restaurants to derive a delivery point for this city"
        return result

    lat, lng = points[profile["city"]]
    credentials = {"email": f"twiggy-eval-{uuid4().hex}@example.test", "password": secrets.token_urlsafe(24)}
    signup = {**credentials, "profile": {**profile, "addressText": "Synthetic evaluation location", "lat": lat, "lng": lng}}
    http_timeout = httpx.Timeout(timeout, connect=8)
    stage = "signup"
    created = False
    headers = None
    started = time.perf_counter()
    async with httpx.AsyncClient(base_url=app_url, timeout=http_timeout, trust_env=False) as client:
        async with httpx.AsyncClient(base_url=gateway_url, timeout=http_timeout, trust_env=False) as gateway:
            try:
                (await client.post("/genie/auth/signup", json=signup)).raise_for_status()
                created = True
                stage = "login"
                token = (await client.post("/genie/auth/login", json=credentials)).raise_for_status().json()["token"]
                headers = {"Authorization": f"Bearer {token}"}
                stage = "chat"
                chat_start = time.perf_counter()
                events = await chat_events(client, headers, case["text"], timeout)
                result["chat_ms"] = round((time.perf_counter() - chat_start) * 1000)
                result.update(stream_summary(events, rates))
                stage = "cart and order history"
                cart_response, order_response = await asyncio.gather(
                    client.get("/genie/cart", headers=headers), client.get("/genie/orders", headers=headers),
                )
                cart = cart_response.raise_for_status().json()
                orders = order_response.raise_for_status().json()
                result["final_cart_total"] = cart.get("total")
                result["final_cart_items"] = [
                    {key: item.get(key) for key in ("dishId", "quantity", "unitPrice", "total")}
                    for item in cart.get("items", [])
                ]
                result["order_count"] = len(orders)
                stage = "scoring"
                score = score_intent(case, events, cart, orders, catalogue, restaurants_by_id=restaurants)
                if case["expect"].get("asks_again_above_2000"):
                    request = organiser_catalogue_request(case["text"])
                    first = high_value_preview(events, cart, profile["budget"], request, catalogue)
                    can_approve = (first and not score["constraint_violations"] and not result["chat_errors"]
                                   and (not require_gemini or result["gemini_reply"])
                                   and all(check["status"] == "passed" for name, check in score["checks"].items()
                                           if name != "asks_again_above_2000"))
                    if can_approve:
                        stage = "first approval"
                        approval = await chat_events(client, headers, "yes", timeout, pending_confirmation=first)
                        order_history = await client.get("/genie/orders", headers=headers)
                        orders_after = order_history.raise_for_status().json()
                        result["first_approval_order_count"] = len(orders_after)
                        result["tool_calls"].extend(event["name"] for event in approval if event["type"] == "tool_call")
                        score = score_intent(case, events, cart, orders, catalogue, restaurants_by_id=restaurants,
                                             approval_events=approval, orders_after_approval=orders_after)
                        if checkout_decision and score["status"] == "passed":
                            stage = f"checkout {checkout_decision}"
                            second = next(confirmation for confirmation in signed_confirmations(approval)
                                          if confirmation.get("secondApproval") is True)
                            decision_check = await check_checkout_decision(
                                client, headers, checkout_decision, second, cart, timeout,
                            )
                            score["checks"][f"checkout_{checkout_decision}"] = decision_check
                            score["status"] = decision_check["status"]
                result.update(score)
                if require_gemini:
                    generated = result["gemini_reply"]
                    result["checks"]["gemini_reply"] = {
                        "status": "passed" if generated else "failed",
                        "reason": "The server emitted text from Gemini." if generated else
                                  "The server did not emit a Gemini-generated reply.",
                    }
                    if not generated:
                        result["status"] = "failed"
                if result["chat_errors"] and not result["constraint_violations"]:
                    result["status"] = "error"
                    result["error"] = "Genie reported a chat error"
            except (httpx.HTTPError, TimeoutError, ValueError, KeyError, TypeError) as exc:
                suffix = f" (HTTP {exc.response.status_code})" if isinstance(exc, httpx.HTTPStatusError) else ""
                result["error"] = f"{stage}: {type(exc).__name__}{suffix}"
            finally:
                result["e2e_ms"] = round((time.perf_counter() - started) * 1000)
                if created:
                    result["account_deleted"] = False
                    if headers:
                        try:
                            deleted = await gateway.delete("/api/account", headers=headers)
                            result["account_deleted"] = deleted.status_code == 204
                        except httpx.HTTPError:
                            pass
    return result


def report_for(args, ids, results, started_at):
    results = sorted(results, key=lambda item: item["id"])
    statuses = Counter(item["status"] for item in results)
    latency = sorted(item["chat_ms"] for item in results if "chat_ms" in item)
    calls = [len(item["tool_calls"]) for item in results if "tool_calls" in item]
    priced = [item["estimated_usd"] for item in results if item.get("estimated_usd") is not None]
    return {
        "started_at": started_at,
        "base_url": args.base_url,
        "model_label": args.model,
        "require_gemini": args.require_gemini,
        "demo_catalogue": args.demo_catalogue.name if args.demo_catalogue else None,
        "gemini_replies": sum(bool(item.get("gemini_reply")) for item in results),
        "workers": args.workers,
        "worker_pause_seconds": args.pause,
        "requested_ids": ids,
        "fallback_budget_rupees": DEFAULT_BUDGET,
        "prices_per_million_usd": dict(zip(("input", "output", "cached_input"), args.prices)) if args.prices else None,
        "attempted": len(results),
        "statuses": dict(statuses),
        "strict_pass_rate": round(statuses["passed"] / len(results), 4) if results else None,
        "constraint_violations": sum(len(item["constraint_violations"]) for item in results),
        "cases_with_violations": sum(bool(item["constraint_violations"]) for item in results),
        "average_tool_calls": round(statistics.mean(calls), 2) if calls else None,
        "chat_latency_p50_ms": round(statistics.median(latency)) if latency else None,
        "chat_latency_p95_ms": latency[math.ceil(len(latency) * 0.95) - 1] if latency else None,
        "complete_usage_cases": sum(bool(item.get("usage") and item["usage"]["complete"]) for item in results),
        "estimated_usd_subtotal": round(sum(priced), 8) if priced else None,
        "priced_cases": len(priced),
        "failed_account_cleanups": sum(item["account_deleted"] is False for item in results),
        "cases": results,
    }


def load_catalogue(dataset, demo_catalogue):
    catalogue = {dish["id"]: dish for dish in read_json(dataset / "dishes.json")}
    restaurants = {restaurant["id"]: restaurant for restaurant in read_json(dataset / "restaurants.json")}
    points = city_points(restaurants.values())
    if demo_catalogue:
        add_catalogue_rows(restaurants, read_json(demo_catalogue / "restaurants.json"), "restaurant")
        add_catalogue_rows(catalogue, read_json(demo_catalogue / "dishes.json"), "dish")
    return catalogue, restaurants, points


async def run(args):
    intents = read_json(args.dataset / "intents.json")
    catalogue, restaurants, points = load_catalogue(args.dataset, args.demo_catalogue)
    ids = {entry["id"] for entry in intents}
    if args.ids and not set(args.ids) <= ids:
        raise SystemExit("One or more requested intent IDs are missing from the dataset.")
    selected = ([entry for entry in intents if entry["id"] in args.ids] if args.ids else intents[:args.limit])
    ids = [entry["id"] for entry in selected]
    if not ids:
        raise SystemExit("No organiser intents selected.")
    if not args.gateway_url:
        host = urlsplit(args.base_url).hostname
        args.gateway_url = "http://127.0.0.1:8080" if host in {"127.0.0.1", "localhost", "::1"} else args.base_url
    args.output.parent.mkdir(parents=True, exist_ok=True)

    async with httpx.AsyncClient(base_url=args.base_url, timeout=10, trust_env=False) as preflight:
        for path in ("/health", "/genie/signup-options"):
            (await preflight.get(path)).raise_for_status()
    limit = asyncio.Semaphore(args.workers)
    started_at = datetime.now(UTC).isoformat()

    async def execute(case):
        async with limit:
            result = await run_case(case, args.base_url, args.gateway_url, points, catalogue, restaurants,
                                    args.prices, args.timeout, args.require_gemini)
            if args.pause:
                await asyncio.sleep(args.pause)
            return result

    results = []
    tasks = [asyncio.create_task(execute(case)) for case in selected]
    for finished in asyncio.as_completed(tasks):
        result = await finished
        results.append(result)
        report = report_for(args, ids, results, started_at)
        temp = args.output.with_suffix(args.output.suffix + ".tmp")
        temp.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        temp.replace(args.output)
        print(f"Case {result['id']:02}  {result['status']:<8}  {result.get('chat_ms', 'n/a')} ms", flush=True)

    print(f"{report['attempted']} attempted • {report['statuses']} • "
          f"{report['constraint_violations']} constraint violations")
    print(f"Report saved to {args.output}")
    unsuccessful = report["statuses"].keys() & {"failed", "error"}
    return int(bool(unsuccessful or report["constraint_violations"] or report["failed_account_cleanups"]))


def main():
    parser = argparse.ArgumentParser(description="Run organiser intents against a running Twiggy Genie app.")
    parser.add_argument("--base-url", type=origin, default="http://127.0.0.1:8000")
    parser.add_argument("--gateway-url", type=origin, help="Gateway origin for test account cleanup")
    parser.add_argument("--dataset", type=Path, default=DATASET)
    parser.add_argument("--demo-catalogue", type=Path, help="Also grade against a separately seeded demo catalogue")
    parser.add_argument("--require-gemini", action="store_true", help="Require a visible Gemini reply for each intent")
    parser.add_argument("--output", type=Path, default=REPORT)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument("--limit", type=int, default=25)
    selection.add_argument("--ids", nargs="+", type=int, help="Run selected organiser intent IDs")
    parser.add_argument("--workers", type=int, default=2, choices=(1, 2, 3, 4))
    parser.add_argument("--pause", type=float, default=0, help="Seconds between intents on each worker")
    parser.add_argument("--timeout", type=int, default=90, help="Chat timeout in seconds")
    parser.add_argument("--model", help="Label for the Gemini model configured on the running server")
    parser.add_argument("--prices", type=float, nargs=3, metavar=("INPUT", "OUTPUT", "CACHED"),
                        help="USD per million input, output and cached input tokens")
    args = parser.parse_args()
    if args.limit < 1 or args.timeout < 1:
        parser.error("--limit and --timeout must be positive")
    if not math.isfinite(args.pause) or args.pause < 0:
        parser.error("--pause must be finite and nonnegative")
    if args.prices and any(not math.isfinite(price) or price < 0 for price in args.prices):
        parser.error("--prices must be finite and nonnegative")
    try:
        return asyncio.run(run(args))
    except httpx.HTTPError as exc:
        print(f"Genie preflight failed: {type(exc).__name__}")
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
