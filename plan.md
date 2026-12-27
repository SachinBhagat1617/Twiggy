# Twiggy Genie backend implementation plan

This plan records the original build sequence for the User, Catalogue, and Ordering Spring Boot services. The integrated local stack now includes Gateway, Config Server, Eureka, FastMCP, and the Genie web app. The first milestone was to connect Catalogue to Neon PostgreSQL, load the supplied data, and fetch a real restaurant menu.

The [problem statement](problemStatement.md) defines the judging contract. FastMCP exposes `/mcp` with the eight required tools. Genie handles conversation and explicit user approvals using those tools. See the [latest feature and verification status](README.md#feature-status) and the [evaluation results](README.md#evals).

See the [high-level design](ARCHITECTURE.md) for deployment boundaries, the [low-level design](LLD.md) for API and workflow details, and the [database design](database%20design.md) for service-owned schemas.

## Build order

| Step | Build | Done when |
| --- | --- | --- |
| 1 | Create the Catalogue Spring Boot Maven service. Configure the PostgreSQL data source, Flyway, and Hibernate validation. | **Run Catalogue** loads connection settings from the local environment file, and Flyway creates the restaurants table in Neon. |
| 2 | Implement the catalogue schema, JSON seed routine, repository queries, and initial menu lookup. | The real dataset loads and a catalogue integration test can retrieve `R001` with the original dish IDs. |
| 3 | Build the separate User service for signup, login, profiles, and the evaluator token endpoint. Complete authenticated catalogue search. | Two identical eval requests create independently authenticated users. Search applies all constraints to the same dish. |
| 4 | Build the separate Ordering service with a user-owned cart, quantity changes, removal, swaps, and persisted request constraints. | A valid cart can be edited. Rejected edits preserve its items and revision. |
| 5 | Build checkout preview, order placement, tracking, and cancellation. | A valid preview can place exactly one order. Guardrail and ownership tests pass. |
| 6 | Add Spring Cloud Config Server and connect the Spring applications as Config clients. | In the integrated stack, the applications load their own non-secret configuration at startup. Catalogue can still run standalone for the first milestone. |
| 7 | Add a private Eureka Server and register the Spring Commerce services. | Running User, Catalogue, and Ordering instances can be located by service ID. |
| 8 | Route Spring Commerce through Gateway and connect FastMCP and Genie. | The exact `POST /api/eval/token` and authenticated `/mcp` routes work on the demo origin. Chat streams to the browser, and `/internal/**` stays private. |
| 9 | Verify the integrated stack against its service-owned Neon databases. | The migrations, catalogue import, and critical Commerce tests pass on Neon. |
| 10 | Connect Genie to the saved preference summaries in User Service for G2. | A preference saved in one chat guides a later chat for that signed-in user. |
| 11 | Add optional G3 live tracking using the order status API and SSE after the required order flow and evals pass. | An order status change appears in the owner's Genie chat without a new message or page refresh. |
| 12 | Show time-of-day and weather suggestions on Genie's signed-in welcome and during chat. | Eligible dishes can rank differently by meal time or weather, and suggestions remain available if the weather provider fails. |
| 13 | Add optional group orders to Ordering after personal checkout passes. | Signed-in friends can join through a shared link and edit their own items. The host can preview and confirm one group order. |

Use the [local setup instructions](README.md#local-setup) to reproduce the integrated stack.

## Runtime and database setup

- Use Java 21, Maven, Spring Web, Spring Data JPA, Spring Security, Bean Validation, and Flyway. Build separate User, Catalogue, and Ordering applications with service-owned data and migrations.

### Database connection

- **Provision a clean target.** Use separate Neon PostgreSQL databases for User, Catalogue, and Ordering. Seed an empty Catalogue database for a new environment.
- **Configure the data sources.** Local Spring services read `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` from their own environments. Catalogue can run from the root VS Code **Run Catalogue** configuration with `catalogueService/.env`. The Vercel profile uses service-prefixed database variables. [Local setup](README.md#local-setup) · [Vercel environment template](deploy/vercel/.env.example)
- **Run PostgreSQL migrations.** Flyway uses `classpath:db/migration`, starting with `V1__create_restaurants.sql`. Hibernate validates the resulting schema. Use **Seed Catalogue** to opt in to the JSON import after migration. [Catalogue import](README.md#catalogue-import)

### Config Server, Eureka, and Gateway

The local stack loads configuration for User, Catalogue, Ordering, and Gateway. User, Catalogue, and Ordering register with Eureka, and Gateway routes the Commerce API. See the [local startup sequence](README.md#run-the-integrated-spring-stack).

- **Config Server.** Build a separate, private Spring Cloud Config Server. Use its `native` filesystem backend with a versioned `config-repo/` directory for shared and service-specific non-secret settings, such as route mappings, timeouts, and simulator intervals. [Config Server filesystem backend](https://docs.spring.io/spring-cloud-config/reference/server/environment-repository/file-system-backend.html)
- **Client startup.** User, Catalogue, and Ordering import remote settings in the `cloud` profile. Gateway imports them outside the `vercel` profile. Start Config Server and Eureka before the integrated applications and supply their private addresses through environment variables. Standalone Catalogue uses its local settings with discovery disabled. [Local startup sequence](README.md#run-the-integrated-spring-stack)
- **Eureka Server.** Run a standalone registry on the private network. Register User, Catalogue, and Ordering as `user-service`, `catalogue-service`, and `ordering-service` using their `spring.application.name`. Gateway and other Spring callers resolve those names with Eureka and Spring Cloud LoadBalancer. Keep the registry and dashboard inside the private network. [Spring Cloud Netflix Eureka](https://docs.spring.io/spring-cloud-netflix/reference/spring-cloud-netflix.html)
- **Gateway.** Define public Commerce routes with targets such as `lb://user-service`, `lb://catalogue-service`, and `lb://ordering-service`. Preserve public signup, login, and the exact eval token path. Gateway validates bearer tokens for protected Commerce routes. Each service enforces ownership, and private endpoints stay on the service network. [Gateway load-balanced routing](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/global-filters.html)
- **FastMCP and Genie.** Python exposes `/mcp`, `/genie/chat`, and the built React app. Genie uses the configured Gateway URL for Commerce and streams chat progress and text via SSE.
- **Vercel release.** The five hosted services use private Vercel bindings with Config Server and Eureka disabled. The root Vercel configuration maps `/api/*` to Gateway and `/mcp` plus the Genie routes to Python. The hosted public URL, streaming, and checkout checks are release steps. [Vercel configuration](vercel.json) · [Deployment guide](deploy/vercel/GITHUB-DEPLOYMENT.md)

## Data model

| Tables | What they store |
| --- | --- |
| `users`, `user_credentials`, `user_profiles`, `profile_allergens` | User ID, signup email and password hash where applicable, city, address and optional coordinates, diet, default budget, and allergen exclusions. Eval users have distinct IDs and isolated profiles. |
| `user_mcp_tokens` | One registered user's personal MCP token digest and expiry. |
| `user_chat_summaries` | G2 preference memory in the User database. One row per user and conversation stores a compact summary, structured food preference hints, and a revision for safe retries. User derives ownership from the verified Commerce login JWT. |
| `restaurants`, `dishes`, `allergens`, `dish_allergens` | Original dataset IDs, restaurant and dish facts, the canonical allergen codes, and each dish's allergen links. |
| `carts`, `cart_items`, `cart_allergen_exclusions` | One active cart per user, restaurant, cart revision, active request constraints, dish IDs, and quantities. |
| `checkout_confirmations`, `checkout_confirmation_items` | Confirmation ID, owner, cart and profile revisions, quoted lines and total, expiration, checkout stage, and consumption state. |
| `orders`, `order_items` | Owner, restaurant, delivery address, totals, placement and cancellation timestamps, and immutable dish names, quantities, and unit prices. |
| `group_carts`, `group_cart_members`, `group_cart_invites`, `group_cart_items`, `group_chat_messages` | Shared cart and delivery terms, members, expiring invitation digests, member-owned dish quantities, and shared chat history. |

Use foreign keys within each service's database, positive-quantity checks, and unique keys for dish IDs and cart lines. Use ID references across service APIs. Enforce one order per successful confirmation and source cart revision with database uniqueness constraints. Store money internally in integer paise and expose documented rupee amounts in API responses. Use UTC timestamps for checkout and order events.

## Catalogue import and search

1. With the `seed` profile active, the importer reads `restaurants.json` and `dishes.json` after Flyway creates the tables. It defaults to `data/twiggy_genie_v1` and accepts a same-format directory override with `TWIGGY_DATA_DIR`.
2. Validate required fields, unique IDs, dish-to-restaurant references, prices, diet values, and spice levels **0–5**. Duplicate dish names are valid, including within the same restaurant. Keep the supplied `R…` and `D…` IDs.
3. Import the catalogue in one transaction. Derive the distinct allergen codes from the selected `dishes.json` and insert the exact codes before writing dish-allergen links. Rerunning the same dataset must keep the same row counts and preserve users, carts, and orders. Use a fresh database or Neon branch when trying an unrelated replacement catalogue, since IDs may be reused.
4. Return structured catalogue fields. Treat the supplied description text as data and omit it from agent-facing results.
5. Filter by city, cuisine, diet, allergens, price, rating, spice, availability, and estimated ETA. A restaurant matches only if at least one dish satisfies the combined filters. Return matching dish IDs and estimated ETAs with the result so the caller can offer a concrete choice.

Estimate travel from restaurant and delivery coordinates using straight-line distance and a documented travel-speed assumption. Add it to the dish’s prep time. For a cart, use the longest dish prep time as the initial parallel-prep assumption. Give city-only eval profiles a documented, fixed location in their city. For regular users, require address coordinates before treating a dish as a match for a specific ETA cap. Use the supplied `is_open` flag as the simulator’s availability check.

The [dataset field guide](data/twiggy_genie_v1/README.md) describes the input format. Catalogue import is a setup operation. The evaluator token endpoint accepts profiles, and normal catalogue requests read from the database.

## REST API contract

These are the implemented core Commerce routes, including `POST /api/eval/token` from the brief. The [low-level design](LLD.md#public-api) covers the full route set and request details.

| Method and path | Request and result |
| --- | --- |
| `POST /api/auth/signup` | Create a user with email, password, and profile. |
| `POST /api/auth/login` | Verify email and password and return a user bearer token. |
| `POST /api/eval/token` | Create a fresh test user from the supplied profile and return `{"token":"..."}`. |
| `GET /api/profile` | With a Commerce login, evaluator, or personal MCP bearer token, return the caller's current `ProfileResponse` with `200` and `Cache-Control: no-store`. |
| `PATCH /api/profile` | With a Commerce login or personal MCP bearer token, update the caller's supplied fields. Return the current profile with `profileRevision` and `updatedAt`. |
| `DELETE /api/account` | With a login bearer token, delete the caller's User account and its User-owned records. Return `204`. |
| `GET`, `POST`, `DELETE /api/mcp-token` | With a Commerce login token, read personal token metadata, issue or rotate a token, or revoke the token. |
| `GET /api/chat-summaries` | Return recent saved preference summaries for the signed-in user. |
| `PUT /api/chat-summaries/{conversationId}` | Save a bounded summary and preference hints for a conversation using a revision. |
| `DELETE /api/chat-summaries/{conversationId}` | Clear the signed-in user's saved memory for that conversation. |
| `GET /api/restaurants` | Return matching open restaurants and dishes. The Commerce query accepts `cuisine`, `maxPrice`, `minRestaurantRating`, `minSpice`, `maxEtaMinutes`, and other explicit filters. FastMCP supplies the caller's profile constraints. |
| `GET /api/restaurants/{restaurantId}/menu` | Return the full menu in dish ID order with availability, opening hours, prices, prep times, and allergen codes. FastMCP applies profile filters to those dishes. |
| `GET /api/signup/options` | Public read of available `cities` and canonical `allergens` from Catalogue. |
| `GET /api/cart` | Return the current cart with its line items, revision, total, and ETA. |
| `PATCH /api/cart` | Set active request constraints such as a lower budget, delivery ETA cap, or additional allergen exclusions. |
| `DELETE /api/cart?expectedRevision=…` | Clear the caller's cart items if the revision matches. |
| `POST /api/cart/items` | Add a `dishId` and positive `quantity` to the cart. |
| `PATCH /api/cart/items/{dishId}` | Set the line’s quantity. |
| `DELETE /api/cart/items/{dishId}` | Remove a line. |
| `POST /api/cart/swap` | Replace a cart item in one operation. |
| `POST /api/cart/preview` | Return the cart summary, `confirmationId`, `expiresAt`, and whether the total needs a second approval. An optional `allowOverBudget` requests a personal budget exception. |
| `POST /api/orders` | Accept `confirmationId` and return a newly placed order or a structured checkout error. |
| `GET /api/orders` | Return paginated order history for the signed-in user. |
| `GET /api/orders/{orderId}` | Return the owner’s order and simulated status. |
| `POST /api/orders/{orderId}/cancel` | Cancel an eligible order belonging to the signed-in user. |
| `GET /api/orders/recent` | Return the signed-in user's recent delivered orders for usual-order suggestions. |

### Evaluator token example

```http
POST /api/eval/token
Content-Type: application/json

{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}
```

```json
{"token":"..."}
```

The public endpoint accepts `veg`, `jain`, `eggetarian`, and `nonveg`. It issues a token for a fresh evaluator account. The caller supplies this bearer at authenticated `/mcp`.

### Authentication and errors

- Hash regular account passwords with a Spring Security password encoder. Issue HS256 bearer tokens using `TWIGGY_JWT_SECRET`, the standard Base64 encoding of at least 32 cryptographically random bytes. Supply the signing secret to User and to Gateway when its Commerce token validator is enabled. Require HS256 and validate signature, issuer, audience, and expiration. Derive the actor from the verified identity and check ownership when reading or changing profiles, carts, confirmations, or orders.
- Route client-facing User, Catalogue, and Ordering requests through Gateway. Use distinct Gateway credentials for each destination and a separate Ordering credential for private profile and quote calls. Verify direct service requests without those credentials are rejected. [Runtime credentials](README.md#runtime-credentials)
- FastMCP verifies the bearer on `/mcp` and forwards the same user token for supported Commerce calls through Gateway. User Service's private profile route serves Ordering's current-policy checks. [Private service calls](LLD.md#private-service-calls)
- Return `400` for invalid requests, `401` for missing or invalid credentials, and `404` for an unknown resource or another user’s owned resource. Use `409` for valid requests blocked by a commerce constraint.
- Commerce returns a stable error `code` and readable `message` for policy failures such as `ALLERGEN_CONFLICT`, `DIET_CONFLICT`, `BUDGET_EXCEEDED`, `RESTAURANT_CLOSED`, `CART_RESTAURANT_MISMATCH`, `CONFIRMATION_EXPIRED`, `CONFIRMATION_STALE`, and `RECONFIRM_REQUIRED`.

## Cart and checkout rules

- **Diet.** `veg` accepts vegetarian dishes. `jain` requires a vegetarian dish with `jain_friendly` set. `eggetarian` accepts vegetarian and egg dishes. `nonveg` accepts all catalogue diet types. Apply allergen exclusions independently for every diet.
- **Allergens.** Check structured tags against the union of profile exclusions and additional request exclusions. Apply both at search, cart mutation, preview, and placement.
- **Budget.** Use the profile budget by default and apply an explicit request cap to the full cart total. Ordering recomputes prices and totals. An opt-in personal preview can exceed the saved profile budget while an explicit cart cap remains binding. Genie displays the total and budget before collecting approval. The ₹2,000 reconfirmation rule also applies.
- **ETA.** Preserve the active request’s ETA cap for the cart. Recalculate the cart ETA when it changes and before placing the order. Reject a checkout that exceeds the cap.
- **Restaurant.** A cart and its order contain dishes from one restaurant. Ordinary cross-restaurant additions are rejected. The browser can request a batch replacement after user approval and a revision check. Each order has its own ETA and tracking timeline.
- **Edits.** Validate a replacement before making a swap. Increment the cart revision on changes to items, quantities, or active checkout constraints. A changed cart requires a fresh preview.

### Placement transaction

1. Preview an eligible cart and issue an opaque confirmation ID with an expiration. Bind it to the authenticated user, exact cart revision, and quoted total.
2. On placement, read current profile and catalogue facts through their APIs before opening the Ordering transaction. Lock the cart and confirmation in a consistent order, then validate the owner, revision, expiration, and consumption state. If current restrictions, availability, prices, or delivery terms invalidate the preview, require a new one.
3. For totals **strictly above ₹2,000**, the first placement attempt moves the confirmation to the reconfirmation stage and returns `RECONFIRM_REQUIRED` with a fresh ID bound to the same revision and total. Persist the transition and invalidate the initial ID. FastMCP passes this result to the client; Genie collects another explicit user reply before submitting the new ID.
4. Create the order and snapshot its lines, consume the valid confirmation, and clear the cart in one Ordering database transaction. A concurrent or repeated request must never create a duplicate order.

The confirmation enforces the checkout sequence in Commerce. Genie controls when to call the operation based on what the user actually said.

## Order-status simulator

Derive stages from the saved placement time and the current time. Use short configurable delays for acceptance and preparation. Switch to `OUT_FOR_DELIVERY` at the saved prep duration, or at 60% of the saved ETA when an older order has no prep duration. Switch to `DELIVERED` at the saved ETA. Track the expected arrival and minutes remaining. Test the transitions with explicit timestamps. Cancellation persists and is allowed before `OUT_FOR_DELIVERY`.

### G3 live tracking

1. Genie authenticates `GET /genie/orders/{order_id}/events` and uses the caller's bearer to read the current status through `GET /api/orders/{orderId}` before opening the SSE stream.
2. While the stream is open, Genie polls every five seconds and sends changes to React. Polling ends on disconnect, a terminal order state, session expiry, or the 60-second stream limit.
3. Each new connection sends the current status before polling resumes. Normal chat turns use `POST /genie/chat`.

`track_order` uses the same status API and remains available on demand.

### G2 preference memory

Use User Service's per-conversation summaries for signed-in Genie's durable preferences. Extract explicit food preferences from the latest user message and write a compact summary and structured hints under the current `conversationId`. Load recent hints and delivered orders when suggesting eligible dishes in a later chat. Use the current profile and request constraints when filtering or checking out. Store summaries and hints in `user_chat_summaries` and keep full transcripts in the chat session. [Memory flow](LLD.md#preference-memory-g2)

## Backend acceptance checks

- [ ] The default Catalogue configuration connects to Neon and Flyway applies the PostgreSQL migrations. **Seed Catalogue** imports the supplied **120 restaurants, 3,000 dishes, seven allergen codes, and 3,133 dish-allergen links**. Rerunning the seed keeps the counts stable.
- [ ] Menu `R001` preserves IDs and distinct records for its duplicate-name dishes. A second same-format catalogue imports its own allergen codes through `TWIGGY_DATA_DIR`. Results for `R007` omit the restaurant’s embedded instructions.
- [ ] Two calls to `POST /api/eval/token` with the same profile create different users. Signup and login work, and a second user cannot read or change another user’s cart, confirmation, or orders.
- [ ] FastMCP verifies each request's MCP bearer and uses the bearer for Commerce calls through Gateway. Test wrong issuer or audience, expired tokens, and deleted accounts. A caller-supplied actor ID cannot change the result.
- [ ] A login token can update only its owner’s profile and delete only its owner’s account. Evaluator tokens cannot call these routes. Verify that deletion removes the account records and the deleted user's token is rejected on both routes.
- [ ] Search applies all requested filters to the same dish and handles ETA at the limit and one minute over. Cart edits reject profile allergens, diet conflicts, closed restaurants, and a total over budget. A failed swap preserves the old line.
- [ ] For a Bengaluru vegetarian eval user excluding peanut, use Pav Bhaji (`D1511`) as the demo fixture. Two portions cost **₹228**. Use a test delivery location with travel of at most 12 minutes to exercise a 30-minute cap.
- [ ] Checkout rejects missing, expired, stale, replayed, and cross-user confirmation IDs. Two simultaneous attempts create exactly one order. A valid high-budget cart with 10 × `D0407` at ₹2,860 exercises the second approval.
- [ ] The simulator advances through every required status at the expected timestamps. Cancellation is persisted and the cutoff is enforced.
- [ ] Catalogue can start standalone. The integrated Spring stack loads the expected per-service configuration from Config Server. The demo origin serves `/api/eval/token` and `/mcp`, preserves chat streams, and rejects public requests to private service paths.
- [ ] In the integrated stack, start two Catalogue instances under `catalogue-service`. Verify that Gateway resolves an available instance through Eureka and keeps the same public route after an instance address changes and the registry updates.
- [ ] Start the integrated services with their own Neon connection settings. Verify the seed, search, and checkout transaction checks before the FastMCP handoff.
- [ ] Save a preference in one chat and verify it guides a later chat for the same account. Confirm another user cannot read it and the current diet, allergens, and budget still constrain suggestions.

### G3 acceptance checks

- [ ] Advance the simulator clock and verify that a changed status reaches the owner's chat over SSE.
- [ ] A different user cannot subscribe to the order. Polling the same state produces no duplicate chat update, and reconnecting shows the latest status.
- [ ] Disconnecting or reaching a final status stops the background polling for that stream.

## Implemented bonus features

### Time-of-day and weather suggestions

1. The signed-in welcome uses the existing filtered Catalogue results and ranks dishes with saved food preferences, delivered orders, weather, and local meal time.
2. The Open-Meteo client uses approximate location and a short timeout. Weather affects ranking when available. Genie can call `get_local_weather` during chat.
3. A welcome dish selection drafts a chat message. The search, cart, and confirmation flows handle any later order request.

- [x] A simulated weather response changes ranking, and provider failure leaves suggestions available.
- [x] Welcome suggestions exclude dishes that break the saved diet, allergen, or budget constraints. The catalogue search limits results to open restaurants.

### Group orders

1. Ordering stores group carts, members, invites, and participant-owned lines. A signed-in host can create an expiring, revocable link for a group using one restaurant and one delivery address. Ordering verifies group membership before loading member policies.
2. Use sign-in and a valid invite to join. Allow members to edit only their own lines. Apply each contributor's diet and allergen exclusions to their own lines and the host's allergen exclusions across the group cart. Compare the full total with the host's budget and any tighter group cap.
3. Bind the group checkout preview to the group revision and host. Require a fresh preview after changes. The host confirms through the normal order endpoint, including the extra approval for totals above ₹2,000. Commit one host-owned order and close the group cart atomically.
4. Persist room messages and stream updates to signed-in members. Route food questions and `@Genie` mentions to menu suggestions. Give the addressed member a confirmation action for an eligible dish and revalidate their current diet and allergies when they add it.

- [x] A valid invite lets a signed-in friend join. Expired or revoked invites are rejected, and members can update only their own quantities.
- [x] Dietary and allergen conflicts block additions. A member or profile change invalidates the host's preview.
- [x] Only the host can place the order. Concurrent placement creates one order. The same run verified personal checkout.
