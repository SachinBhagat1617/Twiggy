# Twiggy Genie

Twiggy Genie is a hackathon project for ordering food through an MCP-capable assistant or Twiggy’s own web chat. A request like “Find me something spicy and vegetarian under ₹300, with no peanuts, that arrives in 30 minutes” should produce a cart that respects those constraints and an order preview the user can approve.

**Project status:** The dataset and challenge brief are available. The application, deployment URL, and eval results are pending.

## Architecture

| Component | Stack | Responsibility |
| --- | --- | --- |
| Commerce API | Spring Boot, Flyway, Neon PostgreSQL | Accounts, profiles, catalogue, cart rules, checkout, and simulated order tracking |
| API gateway | Spring Cloud Gateway | Public entry point for authentication and routing |
| MCP and chat backend | Python, FastMCP, FastAPI | Typed MCP tools over Streamable HTTP and Genie’s chat route, which calls those same tools |
| Genie web app | React | Streaming chat, readable tool calls, and a live cart |

Commerce owns catalogue and order data. Checkout is designed to bind each expiring confirmation ID to the user and the current cart revision. Genie will ask for approval after showing the preview and ask again above ₹2,000.

## Local setup

The repository currently contains the catalogue and planning documents. Service startup commands will be documented here as the services land.

1. Locate the seed files in [`data/twiggy_genie_v1`](data/twiggy_genie_v1). The catalogue has 120 restaurants and 3,000 dishes across six cities. Preserve the supplied restaurant and dish IDs during import. See the [dataset field guide](data/twiggy_genie_v1/README.md).
2. Create a Neon development database. The planned setup uses a pooled connection for Commerce requests and a direct connection for Flyway migrations.
3. Once `.env.example` is available, copy it to a local `.env` and fill in the database connection strings and service credentials. The example will contain placeholders for all required values.
4. Run Commerce migrations and import `restaurants.json` and `dishes.json` before starting the gateway, MCP service, and web app. The seed command is planned to accept a dataset directory so another catalogue in the same format can be imported.

## Evaluator access and test logins

Once the gateway is deployed, set `TWIGGY_BASE_URL` to its URL and request a fresh test user.

```bash
curl -X POST "$TWIGGY_BASE_URL/api/eval/token" \
  -H 'Content-Type: application/json' \
  -d '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
```

The endpoint must return `{"token":"..."}`. In MCP Inspector, select Streamable HTTP, connect to `$TWIGGY_BASE_URL/mcp`, and send the token in the `Authorization: Bearer <token>` header. The accepted diets are `veg`, `jain`, `eggetarian`, and `nonveg`. Each token request creates a fresh user for isolated testing.

**Web test login:** Pending until signup and login are implemented. This section will be updated with the demo access instructions.

### Required MCP tools

- Catalogue: `search_restaurants`, `get_menu`
- Cart: `add_to_cart`, `view_cart`
- Checkout: `preview_order`, `place_order`
- Orders: `track_order`, `cancel_order`

`preview_order` returns a confirmation ID. `place_order` requires that ID while it is valid and unexpired. See the [full challenge brief](problemStatement.md) for the contract and submission checklist.

## Feature status

| Area | Status |
| --- | --- |
| Dataset and challenge brief | Available |
| M1 · Accounts, profiles, and user isolation | Planned |
| M2 · Search, menus, carts, and order simulator | Planned |
| M3 · Remote MCP tools and checkout confirmation | Planned |
| M4 · Genie chat, cart edits, and live cart | Planned |
| M5 · Diet, allergen, budget, and injection safeguards | Planned |
| M6 · End-to-end eval runner and results | Planned |
| Public deployment and `ARCHITECTURE.md` | Pending |

## Evals

The provided [`intents.json`](data/twiggy_genie_v1/intents.json) contains 40 sample requests with expected outcomes. The eval runner will exercise at least 25 end to end and report task success, constraint violations, average tool calls, latency, and cost. Measured results will be added here after the first run.

## AI usage log

| Activity | AI contribution |
| --- | --- |
| Dataset analysis | Codex checked catalogue counts, dish IDs, data quality, and sample intents against the supplied menus. |
| Technical planning | Codex helped outline the Spring Boot, Spring Cloud Gateway, FastMCP, React, and Neon architecture and map it to the judging contract. |
| Documentation | Codex drafted `problemStatement.md` and this README from the supplied brief and submission requirements. |
