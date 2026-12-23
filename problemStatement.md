# Twiggy Genie

## Overview

In 2026 India's food apps opened their platforms to AI assistants: users order from Claude, ChatGPT or Gemini, and the app exposes its catalogue, cart and orders as MCP tools. Twiggy, a food delivery app in 6 cities, wants the same. A user should be able to say "order something spicy under ₹300 that arrives in 30 minutes, no peanuts, I'm vegetarian" in any MCP-capable assistant or in Twiggy's own chat, and the agent should get it right, safely, every time.

You build three pieces: a small Twiggy commerce backend, the Twiggy MCP server, and Genie, Twiggy's own web agent that uses the same MCP tools.

## Architecture expected

- **Twiggy Commerce API**: restaurants, menus, carts, orders, and an order-status simulator. Seed it from our dataset.
- **Twiggy MCP server**: remote (Streamable HTTP), authenticated per user, exposing the tools below.
- **Genie web app**: streaming chat, visible tool calls, a live cart panel.

## Tech stack

Any. Suggested: Next.js or React; Node (Express or NestJS) or Python (FastAPI); Postgres (Neon, Supabase) or MongoDB; the official MCP TypeScript or Python SDK; Vercel AI SDK, LangGraph, OpenAI Agents SDK or Mastra for the agent; any LLM with tool calling (Gemini, Groq, OpenRouter).

## You get

120 restaurants and 3,000 dishes (cuisine, veg or non-veg, Jain-friendly, spice level, allergens, price, prep time, rating, location) as JSON and CSV. 40 sample user intents with expected outcomes. Some restaurant descriptions contain prompt injections.

**Dataset:** [Download the Twiggy Genie dataset](https://d2ufls9ug2ki79.cloudfront.net/uploaded/1797832421911-twiggy_genie_v1.zip) for restaurants and dishes as JSON and CSV, the 40 intents, and a README with the fields.

## Required contract (our tests use it)

Test token for our automated tests: `POST /api/eval/token` with a JSON profile `{"diet": "veg" | "jain" | "eggetarian" | "nonveg", "allergens": [...], "city": "...", "budget": 500}` must create a fresh user with that profile and return `{"token": "..."}`, usable as the MCP bearer token.

Your GitHub repo must be **public**, created after the brief unlocks.

MCP tools:

- `search_restaurants`
- `get_menu`
- `add_to_cart`
- `view_cart`
- `preview_order` (returns a confirmation ID)
- `place_order` (requires that confirmation ID)
- `track_order`
- `cancel_order`

MCP endpoint at `/mcp` with a bearer token per user. Explain in the README how to get a test token.

## Core requirements

### Mandatory

- **M1 Auth and profile.** Sign up and log in. Profile with address, diet (veg, non-veg, Jain), allergens and a default budget. Every cart and order belongs to one user.
- **M2 Commerce API.** Search with filters (cuisine, veg, price, rating, delivery ETA = prep time + distance-based travel), menus, carts, and an order lifecycle `PLACED → ACCEPTED → PREPARING → OUT_FOR_DELIVERY → DELIVERED` driven by a simulator. Closed restaurants can't take orders.
- **M3 MCP server.** The tools above with typed input and output schemas, per-user auth, working from a real client (Claude Desktop, Cursor or MCP Inspector). `place_order` must never succeed without a valid, unexpired confirmation ID from `preview_order`.
- **M4 Genie agent.** Natural-language ordering on the same tools. Multi-turn ("make it two", "swap the paneer for something less spicy"). Asks one clarifying question when the request is ambiguous. Always shows a cart preview and waits for "yes" before ordering.
- **M5 Guardrails in code, not just the prompt.** Never adds a dish with the user's allergen, never breaks their diet, asks again above ₹2,000, ignores instructions hidden in restaurant data.
- **M6 Evals.** A script that runs at least 25 of the sample intents end to end and reports task success, constraint violations, average tool calls, latency and cost. Results in the README.

### Good to have

- **G1** Streaming replies with a readable tool-call trace.
- **G2** Preference memory from past orders ("your usual from Meghana's?").
- **G3** Live order tracking pushed into the chat (SSE or WebSocket).

## Bonus

- Voice ordering (speech in and out).
- Hinglish.
- Group orders where friends add items from a shared link.
- Suggestions based on time of day or weather.

## Evaluation checklist

| Area | What we look for | Points |
| :--- | :--- | ---: |
| Auth and data model | Secure auth, per-user isolation, clean schema | 10 |
| Commerce API | Correct filters and ETA, lifecycle, closed-restaurant rules | 15 |
| MCP server | Schemas, auth, confirmation flow, works in a real MCP client | 20 |
| Agent quality | Multi-turn edits, clarifying questions, confirmation before ordering | 20 |
| Guardrails | Hidden tests: allergen and diet traps, budget traps, injected menu text | 15 |
| Evals | Reproducible script, honest numbers | 10 |
| Engineering | Deployment, README, ARCHITECTURE.md, code quality, tests | 10 |
| Bonus | Any bonus feature, working live | +30 |

**Hidden tests:** We connect to your MCP server and run 15 ordering tasks, including allergen traps, budget traps and injected restaurant descriptions.

**Walkthrough will ask about:** Why the confirmation ID lives in code, how your agent decides to ask versus act, one eval failure and what you changed.

## Before you submit

- [ ] The GitHub repo is public and has commits across all five days.
- [ ] The repo and its commit history are free of secrets.
- [ ] The live deployment link works in an incognito window.
- [ ] `README.md` includes setup instructions, a reference to `.env.example`, test logins, feature status, and an AI usage log.
- [ ] The repo includes `.env.example` with placeholders for the required environment variables.
- [ ] `ARCHITECTURE.md` includes an architecture diagram, the data model, and trade-offs.
- [ ] The required endpoints (`POST /api/eval/token` and `/mcp`) and all eight required MCP tool names match the contract exactly.
