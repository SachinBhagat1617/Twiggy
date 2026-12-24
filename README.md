# Twiggy Genie

Twiggy Genie is a hackathon project for ordering food through an MCP-capable assistant or Twiggy’s own web chat. A request like “Find me something spicy and vegetarian under ₹300, with no peanuts, that arrives in 30 minutes” should produce a cart that respects those constraints and an order preview the user can approve.

**Project status:** The dataset and challenge brief are available. The application, deployment URL, and eval results are pending.

## Architecture

| Component | Stack | Responsibility |
| --- | --- | --- |
| API gateway | Spring Cloud Gateway | Public entry point for authentication and routing |
| User service | Spring Boot, Flyway | Accounts, bearer tokens, delivery profiles, and eval users |
| Catalogue service | Spring Boot, Flyway | Dataset import, restaurant and menu search, allergen names, and ETA estimates |
| Ordering service | Spring Boot, Flyway | Cart rules, checkout confirmations, order placement, and simulated tracking |
| Payment service | Spring Boot, mock provider and Razorpay Test Mode | Optional test payments for placed orders |
| MCP and chat backend | Python, FastMCP, FastAPI | Typed MCP tools over Streamable HTTP and Genie’s chat route, which calls those same tools |
| Genie web app | React | Streaming chat, readable tool calls, and a live cart |

Each Spring service owns its data, starting with in-memory H2 and switching to its own Neon PostgreSQL database later. Ordering binds an expiring confirmation ID to the user and cart revision. Genie asks for approval after showing the preview and asks again above ₹2,000.

See the [high-level design](ARCHITECTURE.md), [low-level design](LLD.md), [database design](database%20design.md), and [backend build plan](plan.md).

## Local setup

The repository currently contains the catalogue and planning documents. Service startup commands will be documented here as the services land.

1. Locate the seed files in [`data/twiggy_genie_v1`](data/twiggy_genie_v1). The catalogue has 120 restaurants and 3,000 dishes across six cities. Preserve the supplied restaurant and dish IDs during import. See the [dataset field guide](data/twiggy_genie_v1/README.md).
2. Start Catalogue with the planned `local` Spring profile for the first build. It will use in-memory H2, run its Flyway migrations, and load the catalogue at startup. Start User and Ordering next with their own H2 databases. Each service's test data resets when its process stops.
3. Prepare each service's `postgres` Spring profile alongside the local build. Keep the database endpoint, username, and password as environment variables. The `local` profiles can run without them. The planned `.env.example` will list the variable names with empty values.
4. On the personal PC, set up each service's Neon database, supply its connection values locally, and activate its `postgres` profile. Use the pooled connection for application requests and the direct connection for Flyway migrations.
5. Run the search, cart, and checkout checks against Neon before connecting the gateway, MCP service, and web app to that environment.

### Catalogue seed command

The seed routine will read `restaurants.json` and `dishes.json` from a dataset directory, verify that each dish references a valid restaurant, and load the records into the configured database. In the `local` profile, it will run inside the Catalogue process at startup so the service can read the same in-memory H2 database. With Neon, the same routine can run as a separate command because the database persists across processes.

Planned command example for Neon, from the repository root:

```bash
seed-catalogue --data-dir data/twiggy_genie_v1
```

To try another catalogue in the same format, point `--data-dir` at its directory and load it into a separate Neon development branch.

## Evaluator access and test logins

Once the gateway is deployed, set `TWIGGY_BASE_URL` to its URL and call `POST /api/eval/token` to create a fresh test user.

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
| Optional Razorpay Test Mode payment | Planned |
| Architecture, low-level, and database designs | Available |
| Public deployment | Pending |

## Evals

The provided [`intents.json`](data/twiggy_genie_v1/intents.json) contains 40 sample requests with expected outcomes. The eval runner will exercise at least 25 end to end and report task success, constraint violations, average tool calls, latency, and cost. Measured results will be added here after the first run.

## AI usage log

| Activity | AI contribution |
| --- | --- |
| Dataset analysis | Codex checked catalogue counts, dish IDs, data quality, and sample intents against the supplied menus. |
| Technical planning | Codex helped outline the Spring Boot, Spring Cloud Gateway, FastMCP, React, and Neon architecture and map it to the judging contract. |
| Documentation | Codex drafted the problem statement, README, backend plan, and architecture, low-level, and database designs from the supplied brief and project decisions. |
