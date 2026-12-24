# Twiggy Genie — Spring Boot Commerce plan

Build the Commerce API across the User, Catalogue, and Ordering Spring Boot services. The first milestone is to connect Catalogue to Oracle Database using a wallet, load the supplied data, and fetch a real restaurant menu. The same service will use Neon PostgreSQL on the personal PC through a second database profile. The backend milestone is a complete order through Spring HTTP, from creating a test user to tracking or cancelling the order.

The [problem statement](problemStatement.md) defines the judging contract. This plan covers **M1** auth and profiles, **M2** commerce, and the backend parts of **M3–M5**. FastMCP will expose `/mcp` with `search_restaurants`, `get_menu`, `add_to_cart`, `view_cart`, `preview_order`, `place_order`, `track_order`, and `cancel_order`. Genie will handle conversation and explicit user approvals. The end-to-end eval runner will use these flows for **M6**.

See the [high-level design](ARCHITECTURE.md) for deployment boundaries, the [low-level design](LLD.md) for API and workflow details, and the [database design](database%20design.md) for service-owned schemas.

## Build order

| Step | Build | Done when |
| --- | --- | --- |
| 1 | Create the Catalogue Spring Boot Maven service. Configure validation, Flyway, and separate Oracle wallet and Neon PostgreSQL profiles. | The `oracle` profile connects with local wallet settings and Flyway creates the Catalogue schema. The `postgres` configuration has placeholders ready for the personal PC. |
| 2 | Implement the catalogue schema, JSON seed routine, repository queries, and initial menu lookup. | The real dataset loads and a catalogue integration test can retrieve `R001` with the original dish IDs. |
| 3 | Build the separate User service for signup, login, profiles, and the evaluator token endpoint. Complete authenticated catalogue search. | Two identical eval requests create independently authenticated users. Search applies all constraints to the same dish. |
| 4 | Build the separate Ordering service with a user-owned cart, quantity changes, removal, swaps, and persisted request constraints. | A valid cart can be edited. Rejected edits preserve its items and revision. |
| 5 | Build checkout preview, order placement, tracking, and cancellation. | A valid preview can place exactly one order. Guardrail and ownership tests pass. |
| 6 | Add Spring Cloud Config Server and connect the Spring applications as Config clients. | In the integrated stack, the applications load their own non-secret configuration at startup. Catalogue can still run standalone for the first milestone. |
| 7 | Add a private Eureka Server and register the Spring Commerce services. | Running User, Catalogue, and Ordering instances can be located by service ID. Optional Payment registers when enabled. |
| 8 | Add Spring Cloud Gateway as the public API entry point. Resolve Spring service routes through Eureka and connect FastMCP and Genie. | The exact `POST /api/eval/token` and authenticated `/mcp` routes work through the gateway. Streaming passes through, and `/internal/**` stays private. |
| 9 | On the personal PC, load the Neon values from each service's `.env` and activate its `postgres` profile. | The same service code starts with Neon, and the migrations, catalogue import, and critical Commerce tests pass. |
| 10 | Add the optional Payment service with a local mock and Razorpay Test Mode configuration. | An existing order can be paid in the test demo. The required MCP ordering flow works with the service disabled. |
| 11 | Add optional G3 live tracking with Kafka and SSE after the required order flow passes. | An order status change appears in the owner's Genie chat without a new message or page refresh. |
| 12 | Add optional time-of-day suggestions in Genie, then connect a weather adapter if available. | The same eligible search results can be ranked differently by time or weather, and suggestions remain available if the weather provider fails. |
| 13 | Add optional group orders to Ordering after personal checkout passes. | Signed-in friends can join through a shared link and edit their own items. The host can preview and confirm one group order. |
| 14 | Add optional stock tracking and checkout reservations after the required flow passes. | Two users try to order the last serving. One order succeeds and the other receives `OUT_OF_STOCK`. |

Start with Steps 1 and 2. Add the catalogue acceptance tests before implementing cart or checkout rules.

## Runtime and database setup

- Use Java 21, Maven, Spring Web, Spring Data JPA, Spring Security, Bean Validation, and Flyway. Build separate User, Catalogue, Ordering, and optional Payment applications with service-owned data and migrations.

### Database connection profiles

Prepare both profile files in each data-owning service's `src/main/resources` directory. Build and test Catalogue against Oracle first, then switch to Neon on the personal PC. This database setup supersedes the earlier H2-first setup described in the companion designs.

| File | Active profile | Connection configuration |
| --- | --- | --- |
| `application-oracle.yml` | `oracle` | Use Oracle JDBC Thin with a wallet connection. Set `SPRING_DATASOURCE_URL` to the form `jdbc:oracle:thin:@<tns-alias>?TNS_ADMIN=<wallet-directory>`. Supply the service's database username and password locally. [Oracle JDBC wallet setup](https://docs.oracle.com/en/cloud/paas/autonomous-database/serverless/adbsb/connect-jdbc-thin-wallet.html) |
| `application-postgres.yml` | `postgres` | Use the PostgreSQL JDBC driver and a pooled Neon JDBC URL for application traffic. Set `SPRING_FLYWAY_URL` to the direct Neon JDBC URL and configure migration credentials as needed. |

- **Select the connection through `.env`.** Set `SPRING_PROFILES_ACTIVE` to `oracle` or `postgres`, and set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` for the selected database and service. Configure the IDE or local launcher to load `.env` into the process environment before starting Spring Boot. Restart the service after changing profiles. [Spring Boot profiles](https://docs.spring.io/spring-boot/reference/features/profiles.html) · [External configuration](https://docs.spring.io/spring-boot/reference/features/external-config.html)
- **Prepare connection placeholders now.** Keep actual endpoints, usernames, passwords, and wallet files outside the repo. List the required variable names in `.env.example`. Give each service its own Oracle schema and database credentials during Oracle testing, and its own Neon database credentials on the personal PC.
- **Use one application model and database-specific migrations.** Configure Flyway to select the Oracle or PostgreSQL migration location for the active profile. The two migration sets create equivalent tables and constraints using SQL supported by their respective databases. Hibernate validates the resulting schema.
- **Set up the target database before switching.** On the personal PC, provision the Neon databases, enter the connection values in each service's `.env`, and start with `postgres`. Run Flyway and the same JSON catalogue import there. Test orders and other data created in Oracle stay in that environment unless we explicitly migrate them.

### Config Server, Eureka, and Gateway

- **Config Server.** Build a separate, private Spring Cloud Config Server. Use its `native` filesystem backend with a versioned `config-repo/` directory for shared and service-specific non-secret settings, such as route mappings, timeouts, and simulator intervals. [Config Server filesystem backend](https://docs.spring.io/spring-cloud-config/reference/server/environment-repository/file-system-backend.html)
- **Client startup.** User, Catalogue, Ordering, Gateway, and optional Payment load their configuration by application name and profile through `spring.config.import`. Give the Spring clients known private Config Server and Eureka addresses through their bootstrap environment. Start Config Server and Eureka before the integrated applications. Require Config Server in the integrated stack. Keep the import optional and set `eureka.client.enabled=false` when running Catalogue standalone. Supply database profile selection, connection details, signing keys, payment credentials, and wallet paths through each application's local or deployment environment. [Spring Cloud Config Client](https://docs.spring.io/spring-cloud-config/reference/client.html)
- **Eureka Server.** Run a standalone registry on the private network. Register User, Catalogue, Ordering, and optional Payment as `user-service`, `catalogue-service`, `ordering-service`, and `payment-service` using their `spring.application.name`. Gateway and other Spring callers resolve those names with Eureka and Spring Cloud LoadBalancer. Keep the registry and dashboard inside the private network. [Spring Cloud Netflix Eureka](https://docs.spring.io/spring-cloud-netflix/reference/spring-cloud-netflix.html)
- **Gateway.** Define explicit public routes with targets such as `lb://user-service`, `lb://catalogue-service`, and `lb://ordering-service`. Preserve public signup, login, and the exact eval token path. Route `/mcp` and `/api/chat` to the configured private Python URL with streaming preserved. The gateway validates User-issued tokens. Each service enforces ownership, and private endpoints remain inside the service network. [Gateway load-balanced routing](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/global-filters.html)
- **FastMCP and Genie.** The Python app uses configured internal URLs from its runtime environment for the first build. Gateway routes to that private Python endpoint. Eureka registration applies to the Spring Commerce services in this design.

## Data model

| Tables | What they store |
| --- | --- |
| `users`, `user_credentials`, `user_profiles`, `profile_allergens` | User ID, signup email and password hash where applicable, city, address and optional coordinates, diet, default budget, and allergen exclusions. Eval users have distinct IDs and isolated profiles. |
| `user_chat_summaries` | Optional G2 memory in the User database. One row per user and conversation stores a compact summary, structured food preference hints, and a revision for safe retries. Genie reads it through authenticated User APIs. |
| `restaurants`, `dishes`, `allergens`, `dish_allergens` | Original dataset IDs, restaurant and dish facts, and an allergen code-to-display-name lookup such as `tree_nut` to `Tree nuts`. |
| `carts`, `cart_items`, `cart_allergen_exclusions` | One active cart per user, restaurant, cart revision, active request constraints, dish IDs, and quantities. |
| `checkout_confirmations`, `checkout_confirmation_items` | Confirmation ID, owner, cart and profile revisions, quoted lines and total, expiration, checkout stage, and consumption state. |
| `orders`, `order_items` | Owner, restaurant, delivery address, totals, placement and cancellation timestamps, and immutable dish names, quantities, and unit prices. |
| `payments`, `payment_attempts` | Optional test payment with the owned order reference, authoritative amount, provider references, and verified status. |

Use foreign keys within each service's database, positive-quantity checks, and unique keys for dish IDs and cart lines. Use ID references across service APIs. Enforce one order per successful confirmation and source cart revision with database uniqueness constraints. Store money internally in integer paise and expose documented rupee amounts in API responses. Use UTC timestamps for checkout and order events.

## Catalogue import and search

1. Read `restaurants.json` and `dishes.json` from a configurable dataset directory. Default to `data/twiggy_genie_v1` and accept a directory override with `TWIGGY_DATA_DIR`.
2. Validate required fields, unique IDs, dish-to-restaurant references, prices, diet values, and spice levels **0–5**. Duplicate dish names are valid, including within the same restaurant. Keep the supplied `R…` and `D…` IDs.
3. Import the catalogue in one transaction. Rerunning the same dataset must keep the same row counts and preserve users, carts, and orders. Use a fresh database or Neon branch when trying an unrelated replacement catalogue, since IDs may be reused.
4. Return structured catalogue fields. Treat the supplied description text as data and omit it from agent-facing results.
5. Filter by city, cuisine, diet, allergens, price, rating, spice, availability, and estimated ETA. A restaurant matches only if at least one dish satisfies the combined filters. Return matching dish IDs and estimated ETAs with the result so the caller can offer a concrete choice.

Estimate travel from restaurant and delivery coordinates using straight-line distance and a documented travel-speed assumption. Add it to the dish’s prep time. For a cart, use the longest dish prep time as the initial parallel-prep assumption. Give city-only eval profiles a documented, fixed location in their city. For regular users, require address coordinates before treating a dish as a match for a specific ETA cap. Use the supplied `is_open` flag as the simulator’s availability check.

The [dataset field guide](data/twiggy_genie_v1/README.md) describes the input format. Catalogue import is a setup operation. The evaluator token endpoint accepts profiles, and normal catalogue requests read from the database.

## REST API contract

`POST /api/eval/token` is fixed by the brief. The other paths below are proposed Commerce REST paths for Spring, FastMCP, and the gateway to share.

| Method and path | Request and result |
| --- | --- |
| `POST /api/auth/signup` | Create a user with email, password, and profile. |
| `POST /api/auth/login` | Verify email and password and return a user bearer token. |
| `POST /api/eval/token` | Create a fresh test user from the supplied profile and return `{"token":"..."}`. |
| `GET /api/profile` | Return the signed-in user’s profile. |
| `PATCH /api/profile` | Update the signed-in user’s address, diet, allergens, or default budget. |
| `GET /api/restaurants` | Return matching restaurants and dishes. Proposed filters include `cuisine`, `maxPrice`, `minRestaurantRating`, `minSpice`, and `maxEtaMinutes`. Apply the authenticated profile and any additional exclusions. |
| `GET /api/restaurants/{restaurantId}/menu` | Return the menu with stable dish IDs, prices, prep, ETA, and eligibility information. |
| `GET /api/allergens` | Return canonical allergen codes and their human-readable display names. |
| `GET /api/cart` | Return the current cart with its line items, revision, total, and ETA. |
| `PATCH /api/cart` | Set active request constraints such as a lower budget, delivery ETA cap, or additional allergen exclusions. |
| `POST /api/cart/items` | Add a `dishId` and positive `quantity` to the cart. |
| `PATCH /api/cart/items/{dishId}` | Set the line’s quantity. |
| `DELETE /api/cart/items/{dishId}` | Remove a line. |
| `POST /api/cart/swap` | Replace a cart item in one operation. |
| `POST /api/cart/preview` | Return the cart summary, `confirmationId`, `expiresAt`, and whether the total needs a second approval. |
| `POST /api/orders` | Accept `confirmationId` and return a newly placed order or a structured checkout error. |
| `GET /api/orders/{orderId}` | Return the owner’s order and simulated status. |
| `POST /api/orders/{orderId}/cancel` | Cancel an eligible order belonging to the signed-in user. |

### Evaluator token example

```http
POST /api/eval/token
Content-Type: application/json

{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}
```

```json
{"token":"..."}
```

Accept `veg`, `jain`, `eggetarian`, and `nonveg`. This endpoint must work without a prior login in the judging environment. The issued token carries the identity of a fresh, ordinary test user and must be usable as the bearer token at `/mcp` once that endpoint is connected.

### Authentication and errors

- Hash regular account passwords with a Spring Security password encoder. Issue signed bearer tokens and validate their signature, issuer, audience, and expiration. Keep signing keys outside source. Derive the actor from the verified identity and check ownership when reading or changing profiles, carts, confirmations, or orders.
- Return `400` for invalid requests, `401` for missing or invalid credentials, and `404` for an unknown resource or another user’s owned resource. Use `409` for valid requests blocked by a commerce constraint.
- Return a stable error `code` and readable `message`. FastMCP and Genie will handle codes such as `ALLERGEN_CONFLICT`, `DIET_CONFLICT`, `BUDGET_EXCEEDED`, `RESTAURANT_CLOSED`, `CART_RESTAURANT_MISMATCH`, `CONFIRMATION_EXPIRED`, `CONFIRMATION_STALE`, and `RECONFIRM_REQUIRED`.

## Cart and checkout rules

- **Diet.** `veg` accepts vegetarian dishes. `jain` requires a vegetarian dish with `jain_friendly` set. `eggetarian` accepts vegetarian and egg dishes. `nonveg` accepts all catalogue diet types. Apply allergen exclusions independently for every diet.
- **Allergens.** Check structured tags against the union of profile exclusions and additional request exclusions. Apply both at search, cart mutation, preview, and placement.
- **Budget.** Use the profile budget by default and apply a lower request cap to the full cart total. Recompute prices and totals on the server. An increase requires an explicit budget change before checkout. The ₹2,000 approval rule applies separately.
- **ETA.** Preserve the active request’s ETA cap for the cart. Recalculate the cart ETA when it changes and before placing the order. Reject a checkout that exceeds the cap.
- **Restaurant.** Start with one restaurant per cart and one restaurant per order. Reject a cross-restaurant addition and keep the existing cart. A separate order has its own ETA and tracking timeline.
- **Edits.** Validate a replacement before making a swap. Increment the cart revision on changes to items, quantities, or active checkout constraints. A changed cart requires a fresh preview.

### Placement transaction

1. Preview an eligible cart and issue an opaque confirmation ID with an expiration. Bind it to the authenticated user, exact cart revision, and quoted total.
2. On placement, read current profile and catalogue facts through their APIs before opening the Ordering transaction. Lock the cart and confirmation in a consistent order, then validate the owner, revision, expiration, and consumption state. If current restrictions, availability, prices, or delivery terms invalidate the preview, require a new one.
3. For totals **strictly above ₹2,000**, the first placement attempt moves the confirmation to the reconfirmation stage and returns `RECONFIRM_REQUIRED` with a fresh ID bound to the same revision and total. Persist the transition and invalidate the initial ID. FastMCP passes this result to the client; Genie collects another explicit user reply before submitting the new ID.
4. Create the order and snapshot its lines, consume the valid confirmation, and clear the cart in one Ordering database transaction. A concurrent or repeated request must never create a duplicate order.

The confirmation enforces the checkout sequence in Commerce. Genie controls when to call the operation based on what the user actually said.

## Order-status simulator

Use the stored `placedAt` timestamp and configurable elapsed-time thresholds to derive `PLACED → ACCEPTED → PREPARING → OUT_FOR_DELIVERY → DELIVERED`. Inject a clock so tests can advance time. Persist cancellation and return `CANCELLED` from then on. The initial cancellation cutoff is `OUT_FOR_DELIVERY`.

### Optional G3 live tracking

1. Add a scheduled worker in Ordering that uses the same simulator clock to detect due status transitions without waiting for a status request. Record each transition and its pending event in the same Ordering transaction.
2. Publish pending `OrderStatusChanged` events from the outbox to Kafka. Key events by `orderId` and include an `eventId`, status version, status, and timestamp. Retain pending events for retry when Kafka is unavailable.
3. Run a Kafka subscriber in Genie. React opens an authenticated SSE stream at `GET /api/chat/orders/{orderId}/events`. Genie verifies order ownership, sends the current status, and pushes subsequent changes to that browser stream. The browser continues to send chat messages through `POST /api/chat`.
4. Ignore duplicate or older events using the event ID and status version. On reconnect, read the current status through REST before resuming the stream. Use a single Genie subscriber for the initial demo.

`track_order` continues to map to `GET /api/orders/{orderId}`. Order placement and on-demand tracking remain available with live events disabled or Kafka unavailable.

## Backend acceptance checks

- [ ] The `oracle` profile connects with the wallet, Flyway applies the Oracle migrations, and the supplied seed produces **120 restaurants and 3,000 dishes**. Rerunning the seed keeps the counts stable.
- [ ] Menu `R001` preserves IDs and distinct records for its duplicate-name dishes. A second valid catalogue imports without code changes. Results for `R007` omit the restaurant’s embedded instructions.
- [ ] Two calls to `POST /api/eval/token` with the same profile create different users. Signup and login work, and a second user cannot read or change another user’s cart, confirmation, or orders.
- [ ] Search applies all requested filters to the same dish and handles ETA at the limit and one minute over. Cart edits reject profile allergens, diet conflicts, closed restaurants, and a total over budget. A failed swap preserves the old line.
- [ ] For a Bengaluru vegetarian eval user excluding peanut, use Pav Bhaji (`D1511`) as the demo fixture. Two portions cost **₹228**. Use a test delivery location with travel of at most 12 minutes to exercise a 30-minute cap.
- [ ] Checkout rejects missing, expired, stale, replayed, and cross-user confirmation IDs. Two simultaneous attempts create exactly one order. A valid high-budget cart with 10 × `D0407` at ₹2,860 exercises the second approval.
- [ ] The simulator advances through every required status with the test clock. Cancellation is persisted and the cutoff is enforced.
- [ ] Catalogue can start standalone. The integrated Spring stack loads the expected per-service configuration from Config Server. The gateway serves the exact evaluator and MCP routes, preserves streams, and rejects public requests to private service paths.
- [ ] In the integrated stack, start two Catalogue instances under `catalogue-service`. Verify that Gateway resolves an available instance through Eureka and keeps the same public route after an instance address changes and the registry updates.
- [ ] Switch to the `postgres` profile using only the local environment configuration. Flyway applies the PostgreSQL migrations. Repeat the seed, search, and checkout transaction checks on Neon. Record the working startup and test commands in the README before the FastMCP handoff.
- [ ] Separately verify mock and Razorpay Test Mode payments against an existing owned order. Check that duplicate verification updates the same record and the required order flow succeeds without the Payment service.

### Optional G3 acceptance checks

- [ ] With no status polling, advance the simulator clock and verify that Genie shows the new status in the owner's chat over SSE.
- [ ] A different user cannot subscribe to the order. Repeated Kafka delivery produces no duplicate chat update, and reconnecting shows the latest status.
- [ ] With the broker unavailable, placement and `track_order` still work and the publisher retries pending events when Kafka returns.

## Optional bonus work

### Time-of-day and weather suggestions

1. Read the delivery city's local time through an injectable clock. Rank eligible dishes by meal time using the existing Catalogue facts and saved food preferences.
2. Add an optional weather adapter that queries by city with a short timeout. Use conditions as a ranking signal and fall back to time-of-day ranking when weather is unavailable. Read these signals per request using the existing profile and catalogue tables.
3. Keep the existing search, cart, and confirmation flow. A suggestion still needs to pass the usual diet, allergen, budget, ETA, and availability checks.

- [ ] With a fixed clock, morning and evening can rank the same eligible menu differently. A mocked weather response changes ranking, and a timeout falls back without blocking suggestions.
- [ ] A closed restaurant or a dish that conflicts with an allergen remains excluded regardless of its time or weather rank.

### Group orders

1. Add group carts, members, invites, and participant-owned lines to Ordering. Let a signed-in host create an expiring, revocable link for a group using one restaurant and one delivery address.
2. Use sign-in and a valid invite to join. Allow members to edit only their own lines. Apply the host's diet and allergens across the group cart and each participant's restrictions to their own lines. Compare the full total with the host's budget and any tighter group cap.
3. Bind the group checkout preview to the group revision and host. Require a fresh preview after changes. The host confirms through the normal order endpoint, including the extra approval for totals above ₹2,000. Commit one host-owned order and close the group cart atomically.

- [ ] A valid invite lets a signed-in friend join. Expired or revoked invites and cross-member edits are rejected.
- [ ] A participant's conflicting allergen or diet blocks that line. A member change invalidates the host's preview.
- [ ] Only the host can place the order. Concurrent placement creates one order. The personal cart and evaluator flow continue to pass with group orders disabled.

## Optional inventory extension

The supplied catalogue includes restaurant availability. To model a dish with a limited number of servings, add optional stock counts and reservations in the Catalogue database. Use explicit counts in the inventory test fixture. Dishes without a configured count follow the existing availability rules. [Dataset field guide](data/twiggy_genie_v1/README.md)

1. **Reserve after final approval.** Ordering uses a stable checkout attempt ID and asks Catalogue to reserve the requested quantities after the user has approved checkout, including the second approval above ₹2,000. Adding to a cart or previewing an order leaves stock available.
2. **Protect the stock rows.** Catalogue locks the tracked dish rows in a consistent order, checks the requested quantities, and reserves the whole set in one local transaction. If any dish is short on stock, return `OUT_OF_STOCK` and leave all counts intact. Different users' carts compete for the same dish stock row.
3. **Place the order against the reservation.** Ordering writes the order and consumes the confirmation in its own transaction. It then finalizes the reservation. If the order attempt fails, release the stock once that failure is confirmed. Reconcile an uncertain outcome against the recorded checkout attempt before releasing the stock.
4. **Make retries safe.** Catalogue recognizes the same checkout attempt ID and returns the existing reservation on an identical retry. Genie handles `OUT_OF_STOCK` by offering a replacement and requesting a fresh preview after the cart changes.

- [ ] Two users with valid previews attempt to place an order for one remaining serving. Exactly one reservation and one order succeed, and available stock never drops below zero.
- [ ] A multi-dish reserve request with one unavailable dish leaves the other stock counts intact.
- [ ] Retrying the same checkout after a timeout does not reserve stock twice. A confirmed failed checkout releases its reservation exactly once.
- [ ] The official seed and required MCP flow still work with inventory disabled.
