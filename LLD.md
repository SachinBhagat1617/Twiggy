# Twiggy Genie low-level design

Twiggy Commerce exposes one public API through Spring Cloud Gateway. User, Catalogue, and Ordering run as separate Spring Boot applications. Python hosts the FastMCP server and Genie chat, and React displays chat, tool activity, and the cart. [Architecture](ARCHITECTURE.md) · [Database design](<database design.md>) · [Challenge brief](problemStatement.md)

## Service responsibilities

| Application | Components | Persistence |
| --- | --- | --- |
| Gateway | Explicit Commerce routes, bearer validation, and verified identity forwarding | Stateless |
| User | Account and profile APIs, evaluator JWTs, personal MCP tokens, chat-summary service | Users, password hashes, profiles, allergens, profile revisions, token digests, and user chat summaries |
| Catalogue | Startup importer, signup options, search, menu, and checkout quote services | Restaurants, dishes, allergen dictionary, dish allergens |
| Ordering | Cart, checkout, and group controllers, policy checks, order simulator, and cancellation | Carts, cart lines, confirmations, orders, order-line snapshots, group carts, members, invites, and items |
| FastMCP and Genie | Typed tools, Commerce HTTP clients, Gemini orchestration, credential-scoped approvals, chat and order streams | Uses User for summaries and Ordering for carts, confirmations, and orders |

Each Spring data service runs Flyway against its own Neon PostgreSQL database in development and deployment. Catalogue uses its default application configuration and `classpath:db/migration`. Hibernate validates each schema. Services exchange IDs and typed payloads over HTTP. Each service queries and writes its own database.

### Authentication and routing

- User uses BCrypt for passwords and issues HS256 bearer tokens from `TWIGGY_JWT_SECRET`, the standard Base64 encoding of at least 32 cryptographically random bytes. JWTs expire after one hour and have issuer `twiggy-user`. Login JWTs have audiences `twiggy-commerce` and `twiggy-mcp`. Evaluator JWTs have audience `twiggy-mcp` and are attached to a fresh evaluator account and profile.
- Gateway accepts signup, login, signup options, and evaluator token issuance without a prior bearer. Evaluators can read their own profiles and perform the personal catalogue, cart, and order operations needed by the required MCP tools. Recent order history, account deletion, clearing an entire cart, token management, and group membership operations require a Commerce login JWT.
- Gateway accepts a Commerce login JWT or a valid personal MCP token for profile edits and chat summaries. FastMCP exposes the confirmed profile-update tools to those credentials with the `twiggy:profile:edit` scope. User derives the account from the verified actor supplied by Gateway.
- Gateway strips client-supplied identity and service credential headers. It injects a destination-specific credential for User, Catalogue, or Ordering. Protected profile, account, cart, and order requests also carry the verified actor's user ID. The receiving service authenticates Gateway before using that ID for ownership checks.
- Ordering sends `TWIGGY_ORDERING_UPSTREAM_KEY` on private calls to User and Catalogue. It forwards the original user bearer to User for the current profile and checks that the returned user ID matches the verified actor. User still verifies tokens on its private profile and chat-summary routes.
- Gateway's explicit route list excludes `/internal/**`. Ordering accesses current profile and catalogue data through the private service network. The `cloud` profile resolves registered services through Eureka. The `vercel` profile uses the service URLs supplied by Vercel bindings. Gateway checks the configured destination before it forwards any identity headers or credentials.
- FastMCP verifies the bearer at stateless Streamable HTTP `/mcp` and forwards it to Gateway for Commerce calls. Genie uses the LangChain MCP adapter with the signed-in actor and either the in-process MCP endpoint or `TWIGGY_MCP_URL`. Provider prompts and tool traces exclude credentials.
- Gateway validates a personal MCP bearer against User Service on each eligible request. FastMCP exchanges it with `/api/mcp/session` for the verified owner and expiry. User Service stores a SHA-256 digest, checks expiry against server time, and serializes rotation and revocation against the owning account. Personal token management uses the Commerce login JWT.

### Deployment profiles

| Setting | Local Docker Compose | Vercel |
| --- | --- | --- |
| Spring configuration | User, Catalogue, and Ordering use `cloud`. Gateway imports its explicit route table from Config Server. | The four Java services use `vercel` and run with Config Server and Eureka disabled. Gateway loads the equivalent route table from its packaged `application-vercel.yaml`. |
| Service discovery | Gateway routes by Eureka service ID. Ordering resolves User and Catalogue on the Compose network. | Vercel injects target URLs into the callers. Gateway receives `TWIGGY_USER_URL`, `TWIGGY_CATALOGUE_URL`, and `TWIGGY_ORDERING_URL`. Ordering receives the User and Catalogue URLs, and Genie receives `TWIGGY_GATEWAY_URL`. |
| Database settings | Each Spring data service receives its own `SPRING_DATASOURCE_*` values from its service environment file. | `TWIGGY_USER_DB_*`, `TWIGGY_CATALOGUE_DB_*`, and `TWIGGY_ORDERING_DB_*` select the three JDBC connections. |
| Public ingress | Compose publishes Genie on `127.0.0.1:8000` and Gateway on `127.0.0.1:8080` by default. | `vercel.json` routes `/api/*` to Gateway and `/`, `/genie`, `/genie/*`, `/health`, and `/mcp` to Genie on the same HTTPS origin. The containers listen on port `8000`, set through project `PORT=8000`. |

Update the local and Vercel Gateway route tables together when changing a Commerce route. Keep Vercel service URLs in bindings so each Preview or Production deployment reaches its own services. Local smoke tests verified the Vercel profiles and the evaluator-to-MCP flow on loopback. Verify the hosted build and public endpoints before sharing the URL. [Deployment guide](deploy/vercel/GITHUB-DEPLOYMENT.md) · [Service bindings](https://vercel.com/docs/services/bindings)

## Public API

All money examples below are in rupees. Services convert monetary values to integer paise, store timestamps in UTC, and expose ISO 8601 timestamps. Catalogue IDs preserve their dataset values.

| Service | Method and path | Input and result |
| --- | --- | --- |
| User | `POST /api/auth/signup` | Email, password, and profile. Returns `201` and `{userId}`. |
| Catalogue | `GET /api/signup/options` | Gateway makes the seeded catalogue's sorted cities and allergen codes available before signup. |
| User | `POST /api/auth/login` | Email and password. Returns a bearer `token`. |
| User | `POST /api/eval/token` | Flat `{diet, allergens, city, budget}`. Creates a fresh user and returns `{token}`. |
| User | `GET /api/profile` | Requires a valid Commerce login, evaluator bearer, or personal MCP token and derives the actor from it. Returns the same `ProfileResponse` as PATCH with `200` and `Cache-Control: no-store`. |
| User | `GET /api/mcp-token` | Returns `{expiresAt}` for the current personal token, or `{expiresAt:null}` when there is no active token. Requires a Commerce login. |
| User | `POST /api/mcp-token` | Accepts `{durationDays}` with 1, 7, 30, or 90, or `{expiresAt}` with a future ISO 8601 timestamp within 90 days. Atomically replaces the account's token and returns `201` with `{token, expiresAt}`. Requires a Commerce login. |
| User | `DELETE /api/mcp-token` | Revokes the account's personal token and returns `204`. Requires a Commerce login. |
| User | `PATCH /api/profile` | Accepts a valid Commerce login JWT or personal MCP bearer and a flat partial profile. Returns the current profile, `profileRevision`, and `updatedAt` with `200`. |
| User | `DELETE /api/account` | Requires a login bearer token. Deletes the caller's User Service account and account records in one transaction. Returns `204`. |
| User | `GET /api/chat-summaries` | Lists the caller's recent summaries and preference hints. Requires a Commerce login JWT or personal MCP bearer. |
| User | `PUT /api/chat-summaries/{conversationId}` | Saves `{summaryText, preferenceHints, revision}` for the caller and conversation. An identical retry returns the existing row. A stale revision or different content at the same revision returns `409`. |
| User | `DELETE /api/chat-summaries/{conversationId}` | Deletes the caller's saved summary and hints for the given conversation. |
| Catalogue | `GET /api/restaurants` | Accepts `city`, `cuisine`, `maxPrice`, `minRestaurantRating`, `minSpice`, `vegType`, `diet`, and `excludeAllergens`. Supply `lat` and `lng` with an ETA filter in `maxEtaMinutes`. Returns matching restaurants with eligible dish IDs and ETAs when a location is available. |
| Catalogue | `GET /api/restaurants/{restaurantId}/menu` | Returns the full structured menu in dish ID order, including prep minutes and allergen codes. The MCP tool applies the user's eligibility filters. |
| Ordering | `GET /api/cart` | Returns the caller's cart lines, `revision`, `total`, estimated ETA, and active constraints. |
| Ordering | `PATCH /api/cart` | Patches cart constraints. Set `maxEtaMinutes` to an integer to constrain ETA, or `null` to clear that cap. Omitted constraints retain their values. |
| Ordering | `DELETE /api/cart?expectedRevision={revision}` | Clears items for the given expected cart revision. Requires a Commerce login JWT. |
| Ordering | `POST /api/cart/items` | Adds `{dishId, quantity}` with optional `constraints` and `allowOverBudget` in one cart write. The `?batch=true` variant accepts up to 12 selected dish IDs, `restaurantId`, `expectedCartId`, `expectedRevision`, and optional `replace` and `constraints` for an atomic add or replacement. |
| Ordering | `PATCH /api/cart/items/{dishId}` | Sets a positive `{quantity}` and returns the updated cart. |
| Ordering | `DELETE /api/cart/items/{dishId}` | Removes the line and returns the updated cart. |
| Ordering | `POST /api/cart/swap` | Replaces `{dishId, replacementDishId}` in one operation and returns the updated cart. |
| Ordering | `POST /api/cart/preview` | Returns `{cart, confirmationId, expiresAt, requiresReconfirmation, overBudget, budget}`. The cart contains its total and ETA. Accepts the optional saved-budget exception flag `allowOverBudget`. |
| Ordering | `POST /api/orders` | Accepts `{confirmationId}`. Returns `201` with the order or `409` with `RECONFIRM_REQUIRED` and a rotated confirmation when required. |
| Ordering | `GET /api/orders/{orderId}` | Returns the caller's order snapshot and simulated status. |
| Ordering | `POST /api/orders/{orderId}/cancel` | Cancels an eligible order owned by the caller. |
| Ordering | `POST /api/orders/{orderId}/demo/advance` | With the demo enabled, accepts `{expectedStatus}` matching the current stage and advances the caller's order one stage. Requires a Commerce login JWT. |
| Ordering | `GET /api/orders` | Lists the caller's paged order history and simulated status. Requires a Commerce login JWT. |
| Ordering | `GET /api/orders/recent` | Lists recent delivered orders owned by the signed-in user, including restaurant and ordered dish details for usual-order suggestions. Requires a Commerce login token. |
| FastMCP | `/mcp` | Exposes authenticated Streamable HTTP and typed MCP tools. |
| Gateway | `GET /api/mcp/session` | Verifies the bearer and returns `{userId, expiresAt}` for FastMCP. |
| Genie | `POST /genie/chat` | Receives text, recent history, `conversationId`, and optional language, cart, and confirmation context. With `reportProgress: true`, also emits typed writing and thinking events. |
| Genie | `GET /genie/catalogue` and `GET /genie/catalogue/{restaurant_id}/menu` | Serves the signed-in Explore page with dishes filtered by profile, optional text/cuisine and price, spice, and ETA filters. |
| Genie | `GET /genie/orders` and `GET /genie/orders/{order_id}` | Returns paged history and an individual order for the signed-in browser user. |
| Genie | `POST /genie/orders/{order_id}/cancel` and `POST /genie/orders/{order_id}/demo/advance` | Forwards the signed-in owner's order actions. The demo route accepts `{expectedStatus}` and sends the stage to Ordering. |
| Genie | `GET /genie/orders/{order_id}/events` | Streams snapshots for the owner of the order. Uses the signed-in browser JWT. |
| Genie | `GET /genie/recommendations` | Returns the signed-in user's delivery city, nullable current weather, and up to three eligible dishes with prices, available ETAs, and ranking reasons. |
| Genie | `GET /genie/weather` | Returns refreshed conditions for the signed-in user's delivery location. |
| Genie | `GET`, `POST`, or `DELETE /genie/mcp-token` | Forwards the signed-in user's credential management request to Gateway. |
| Genie | `GET /genie/memory` | Lists the signed-in user's saved summaries for the React interface. |
| Genie | `DELETE /genie/memory/{conversationId}` | Removes a saved conversation summary for the signed-in user. |

The evaluator token payload is `{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}`. Accept `veg`, `jain`, `eggetarian`, or `nonveg`. Repeated identical requests create independent users. Return exactly `{"token":"..."}` and accept that token at `/mcp`.

Profile updates accept `displayName`, `diet`, `allergens`, `city`, `budget`, `addressText`, `lat`, and `lng`. They can also include `expectedProfileRevision` to reject stale changes. An empty array clears the allergen exclusions. Explicit `null` clears `addressText` or a pair of coordinates. A city or address change without new coordinates clears the previous coordinates. A changed profile advances `profileRevision`.

### Private service calls

| Endpoint | Caller and payload |
| --- | --- |
| User `GET /internal/profiles/me` | Ordering sends its upstream credential and the user's bearer. User derives the actor from the JWT's `sub` or the personal token's owner and returns their current profile. |
| User `POST /internal/mcp-tokens/verify` | Gateway sends its existing User Service credential and the personal token as a bearer. User returns `{userId, expiresAt}` or `401`. |
| User `POST /internal/profiles/group-policies` | Ordering checks membership and supplies its service key and the caller's Commerce bearer token. The lookup accepts `{groupId, memberUserIds}` and returns `{userId, diet, allergens, profileRevision}` for those members. |
| User `/internal/profiles/me/chat-summaries` and `/{conversationId}` | Private forms of the user-scoped chat summary listing, update, and deletion endpoints. |
| Catalogue `GET /internal/catalogue/restaurants/{restaurantId}` | Ordering sends its upstream credential to check the host's chosen restaurant, city, open status, and coordinates when creating a group cart. |
| Catalogue `POST /internal/catalogue/quotes` | Ordering sends its upstream credential, dish IDs, excluded allergen codes, and optional delivery coordinates in one request. Returns restaurant status, coordinates, and estimated travel time with each dish's name, dietary fields, allergens, price, and prep time. Reports missing dish IDs and unknown excluded allergens explicitly. |

The private profile endpoint checks the HS256 signature, expiry, and UUID subject on login and evaluator tokens with issuer `twiggy-user` and audience `twiggy-mcp`. For personal tokens it checks the stored digest and expiry. It returns `200` with the current user profile and `401` for a missing or invalid token or a deleted account. Keep this endpoint on the private service network.

For conversation memory, Genie sends the browser's Commerce login JWT through Gateway. User derives the owner from the verified caller and retrieves up to 20 recent summaries. The group policy lookup accepts up to 100 verified member IDs and returns policies in request order with duplicates collapsed. A missing profile causes the group lookup to fail with `404`.

Return errors as `{code, message}` with typed details when needed. Use `400` for malformed requests, `401` for missing or invalid authentication, `403` for a disallowed service actor, `404` for an unknown resource or an owned resource belonging to another user, `409` for a commerce conflict, and `503` for an unavailable dependency. Map stable codes into MCP tool results so Genie and external clients can explain the issue or ask for a revised request.

## Catalogue, profile, and cart rules

1. With the `seed` profile active, the Catalogue importer reads `restaurants.json` and `dishes.json` after Flyway creates the tables. Use the default dataset or configure a same-format directory with `TWIGGY_DATA_DIR`. Validate IDs, references, required fields, prices, diet values, and spice levels 0–5. Insert each distinct allergen code exactly as supplied in `dishes.json` before writing the dish-allergen links in the same idempotent import transaction. Report readiness after the import. Repeated display names are valid dish variants and keep their original IDs.
2. Use the seeded `is_open` flag as the availability guard and return `open_hours` as display metadata. Apply combined search filters to the same dish. Project structured fields into response DTOs and leave raw restaurant descriptions out of model-bound responses.
3. Estimate travel from straight-line distance and a configured travel speed. Add travel to dish prep time and use maximum line prep for the cart. A regular profile stores an address and optional latitude and longitude. A regular user needs coordinates for an ETA cap or checkout. For eval users without coordinates, use the mean restaurant location for their city in the organiser dataset.
4. Apply the current profile diet and any stricter request diet. `veg` admits vegetarian dishes. `jain` requires a vegetarian dish marked Jain-friendly. `eggetarian` admits vegetarian and egg dishes. `nonveg` admits every catalogue diet type. Compare structured allergen tags against the union of profile and request exclusions. The profile budget is the default limit. An explicit cart budget cap applies to the full payable amount even when a preview opts into a saved-budget exception. Recompute prices from Catalogue and sum the line totals.
5. Maintain one personal cart per user and one restaurant per cart. `PATCH /api/cart` sets or clears active ETA, budget, and exclusion constraints. The saved ETA can carry over from an earlier search or dish selection and stays in the cart after removing its last line. Chat and Preferences read the cap from Commerce. Open-ended chat recommendations apply the active cap. Switching a nonempty cart to a different restaurant needs explicit approval in Genie.
6. For cart mutations that may change eligibility or price, read the current profile and batch-quote the proposed items, then lock the cart and verify its revision before committing. A changed cart advances the revision and invalidates any older checkout preview. An invalid change preserves the previous contents and revision. Removing a line can reduce a cart that is awaiting review.

## Checkout and tracking

1. **Preview.** Read the current cart, User profile, and Catalogue quotes. Reject an empty cart, ineligible line, closed restaurant, explicit budget-cap violation, or ETA beyond the saved limit. A saved-budget exception requires the opt-in preview flag. Genie shows both the total and the saved budget for that exception. Validate the cart revision before persisting the opaque confirmation ID and binding it to the owner, cart revision, profile revision, and quoted terms. Return the cart, total, ETA, and confirmation with a default 300-second expiry.
2. **Placement validation.** Read the submitted confirmation and cart, then fetch profile and catalogue data before opening the write transaction. Fail closed on a timeout or missing checkout data. Recompute eligibility, total, and ETA. Changed terms require a new preview. Use the values observed in these reads for placement validation.
3. **Atomic decision.** Lock the cart and confirmation in a consistent order. Verify the authenticated owner, current cart revision, terms against the saved preview, expiration, and unused state. For amounts strictly above ₹2,000, the first attempt invalidates the initial ID and persists a second-stage ID with the same terms and expiration. Return `RECONFIRM_REQUIRED` with the rotated `confirmationId` and `expiresAt`. Commit the rotation as a normal result even when the HTTP layer maps it to `409`.
4. **Order creation.** For an ordinary valid confirmation or a valid second-stage confirmation, snapshot the ordered dishes, quantities, prices, delivery address, total, longest preparation time, and checkout ETA. Consume the confirmation, create the order, clear the cart, and increment the revision in the same Ordering transaction. A uniqueness constraint on source cart and revision prevents two orders from the same cart snapshot. Replays produce a typed conflict.
5. **Simulator.** `ACCEPTED` and `PREPARING` default to 5 and 15 seconds within the preparation window. `OUT_FOR_DELIVERY` starts when saved prep time elapses, or at 60% of saved ETA for older orders missing prep time. `DELIVERED` starts when saved ETA elapses. Tracking returns expected arrival and remaining time rounded up to a minute. Cancellation can occur before `OUT_FOR_DELIVERY` and persists `cancelledAt`. The optional demo advance endpoint requires an enabled flag, a registered owner, and the expected current stage.
6. **Live tracking.** After checking ownership via Gateway, `GET /genie/orders/{order_id}/events` sends the first order snapshot and reads its status through Gateway every five seconds. Changes emit `order` events. Unchanged snapshots emit keep-alive comments. A stream ends on terminal status, disconnection, JWT expiry, or the 60-second stream deadline. React reconnects active tracking in Chat and Orders when a normal stream ends.

Genie renders the preview before requesting explicit approval. Its chat code verifies a signed approval context tied to the user and Ordering confirmation ID before it acts on a new affirmative user turn. On `RECONFIRM_REQUIRED`, it asks again and submits the rotated ID only after a separate affirmative turn. External MCP clients receive the preview and reconfirmation signals and collect their user's approval. Ordering independently enforces the stored confirmation sequence and applicable budget.

## MCP tool mapping

Tool schemas validate inputs and return structured results for the current user. Prices, availability, ownership, and eligibility come from Commerce responses.

| Required tool | Typed arguments | Commerce operation |
| --- | --- | --- |
| `search_restaurants` | Optional search filters | `GET /api/restaurants` |
| `get_menu` | `restaurant_id`, optional tighter filters | `GET /api/restaurants/{restaurantId}/menu` |
| `add_to_cart` | `dish_id`, optional `quantity`, `action`, `replacement_dish_id`, and optional tighter constraints for additions | Cart item add, quantity, remove, and swap routes |
| `view_cart` | Empty object | `GET /api/cart` |
| `preview_order` | Optional `allow_over_budget` | `POST /api/cart/preview` |
| `place_order` | Required `confirmation_id` | `POST /api/orders` |
| `track_order` | `order_id` | `GET /api/orders/{orderId}` |
| `cancel_order` | `order_id` | `POST /api/orders/{orderId}/cancel` |

`add_to_cart` supports `add`, `set_quantity`, `swap`, and `remove`. An add with tighter constraints validates the constraints and item in one change. Genie asks one focused question before a write when it cannot resolve the target or quantity. The additional scoped `preview_profile_update` and `apply_profile_update` tools support the profile approval flow. `get_local_weather` is read-only.

## Genie chat stream and model failures

`POST /genie/chat` authenticates the browser session, chooses the turn path, and streams SSE. `tool_call` and `tool_result` describe activity. `catalogue`, `cart`, and `order` update their respective interface panels. Confirmation events carry typed approval data verified by Twiggy. `text` carries assistant copy. `reply_status` is opt-in and marks Gemini thinking or writing. The browser reads and renders events incrementally while the connection remains open. The response uses `Cache-Control: no-store, no-transform` and `X-Accel-Buffering: no`.

Scoped read and write tools use the signed-in user's identity. Greetings and certain local actions complete without calling Gemini. When Gemini writes a recommendation, clarification, or no-match reply, Genie releases validated sentences before provider completion. Checkout copy is checked as a whole for required review wording and for the exact displayed amounts when an exception applies. Order placement stays behind the server-verified preview and approval path.

Each Python app process admits up to three concurrent and 60 per-minute Gemini attempts by default, with a five-second wait for admission. A transient model failure before reply text and a mutating action can trigger one retry. For a provider `429`, the wait hint must be at most five seconds. Four consecutive transient failures open the circuit for 30 seconds, followed by one recovery probe. Commerce operations and existing confirmation state are outside the retry scope. See the supported settings in the [sample environment](mcp_server/.env.example).

## Preference memory (G2)

Genie extracts bounded, explicit food preferences from the latest user message. For example, “I prefer mild food” can become a short summary plus a structured preference hint for that conversation. User owns `user_chat_summaries` and scopes reads, writes, and deletes to the verified owner. Genie loads up to eight recent hints and five recent delivered personal orders to suggest candidates. Requirements in the current request guide the current order.

The browser sends up to 12 recent messages for follow-ups. Only the compact summary and hints are stored by conversation ID for preference memory. Genie treats saved preferences and delivered order history as user data. Commerce checks availability and current diet, allergens, and budget before adding a suggestion. If the memory lookup fails, Genie uses the current chat and the regular ordering checks.

## Group orders

Ordering owns group carts, members, invite records, and items in its own database. A group has one host, one restaurant, one delivery address, one shared budget, and one revision. Each item is keyed by `(groupId, memberUserId, dishId)`, so two members can add the same dish and edit their own quantities independently.

| Ordering endpoint | Contract |
| --- | --- |
| `POST /api/group-orders` | Accept `{restaurantId, budgetCap?, maxEtaMinutes?}` and add the host as the first member. Use the host's delivery profile and default budget, with an optional lower budget cap and an optional ETA cap. Return `{group, inviteToken, inviteExpiresAt}`. The React group-order page builds the share link with the token in its URL fragment. |
| `POST /api/group-orders/join` | A signed-in user submits `{inviteToken}`. Verify the token belongs to an open group, is unexpired, and remains active. A retry with a valid invite returns the same membership. |
| `GET /api/group-orders/{groupId}` | The host or a member reads the shared cart, revision, and totals. The response includes `currentUserId` and `memberUserId` on each item so the browser can identify who may edit it. Member profiles and invite secrets stay private. |
| `PUT /api/group-orders/{groupId}/items/{dishId}` | A member sets a positive `{quantity}` for their line. Ordering derives the member ID from the authenticated user. |
| `DELETE /api/group-orders/{groupId}/items/{dishId}` | A member removes their own line. |
| `DELETE /api/group-orders/{groupId}/invite` | The host revokes the active invite so additional users cannot join with it. |
| `POST /api/group-orders/{groupId}/preview` | The host previews the validated shared cart and receives a host-bound checkout confirmation ID. |
| `GET /api/group-orders/{groupId}/chat` | A current member reads the last 50 messages, or the next batch after a supplied message ID. |
| `POST /api/group-orders/{groupId}/chat` | A current member posts text. Ordering derives the sender and display name from the authenticated account. |
| `GET /api/group-orders/{groupId}/chat/context` | Genie presents a protected service credential and a member's bearer. Ordering returns the current menu context, limits, and member policies. The browser roster exposes member IDs and display names. |
| `POST /api/group-orders/{groupId}/chat/{messageId}/reply` | With the same protection, Genie saves one reply to a message by the authenticated member. A targeted confirmation carries `recipientId` and one `suggestedDishId` or an ordered list of up to three `suggestedDishIds`. |
| `POST /api/orders` | The host submits `{confirmationId}`. Ordering identifies the group from the confirmation and uses the existing placement contract. |

The React page authenticates the `/genie/group-orders/{groupId}/chat/ws` connection in its first frame and includes the last displayed message ID when reconnecting. Genie verifies membership through Ordering before delivering messages. The addressed member can confirm a targeted suggestion using the member item endpoint, which validates the dish again before writing the cart.

Ordering stores a digest for the opaque invite token, its 24-hour expiry, and its revocation state. The invite permits joining as an authenticated user. The token stays out of HTTP page URLs and agent context. Ordering closes the invite when the group is finalized.

When a member adds an item or changes its quantity, Ordering checks each contributor's current diet and allergen exclusions on their own lines. The host's current allergen exclusions apply to all lines. A vegetarian host can add a vegetarian dish while a non-vegetarian guest adds a dish eligible for the guest. Ordering also checks restaurant availability, the shared cap set when the group was created, and ETA. Host edits and checkout apply the host's current profile budget. Members can remove items even when other dishes need review. New memberships and successful changes increment the revision.

At preview and final placement, Ordering authenticates the host and reads the group membership before requesting current contributor constraints from a private User policy read. That read permits only Ordering and returns diet, allergen, and policy revision fields for the IDs Ordering verified against group membership. Use a batched Catalogue quote for the selected dishes. Bind the confirmation to the host, group ID, revision, and validated terms. Recheck the current terms and lock the group and confirmation in the Ordering transaction. Consume the confirmation, create one host-owned order, and finalize the group atomically. Use the same second-approval rule above ₹2,000 and require a new preview after a group edit.

## Time and weather ranking

`GET /genie/recommendations` authenticates the signed-in user, then reads eligible catalogue dishes, preference memory, and current weather. Welcome ranking gives the current meal period priority, followed by saved usuals and likes, exact dish IDs from delivered orders, and weather fit. It removes matches for saved dislikes and deduplicates named variants. At most three results reach the welcome panel. The panel drafts a message when the user chooses a dish.

`get_local_weather` is a read-only MCP tool with no arguments. It resolves the user's delivery location from their authenticated profile and returns a city and a nullable weather result with temperature, condition, observation timestamp, and weather code. The Open-Meteo client rounds coordinates, falls back to approximate city centres for the six supported cities when necessary, uses a three-second timeout, and caches successes for five minutes. When conditions are unavailable, Genie uses preferences and meal time. Commerce still applies availability, diet, allergens, budget, and ETA constraints on search and checkout as applicable.

## Voice and Hinglish

React uses browser speech recognition to append the final transcript to the draft. Only **Send** submits the text. **Read aloud** plays a completed reply using an available speech synthesis voice. The microphone and playback stop when the user starts a new chat or signs out. Audio stays on the browser's speech path, and Genie receives the submitted text.

Genie gives `hi-IN` replies in Hinglish using Hindi words in Devanagari and familiar English terms. It can respond to a greeting locally, and maps common Hindi names such as `मूंगफली` to the catalogue's `peanut` allergen. Exact submitted `haan` and `हाँ` confirmations follow the same signed-preview, immutable cart, and reconfirmation checks as `yes`.

## Acceptance checks

Use these local checks before recording a result. The README records completed run metrics and describes the separate demo fixture. [Evals](README.md#evals)

- Start the Spring applications against isolated Neon PostgreSQL databases, import the supplied **120 restaurants, 3,000 dishes, seven allergen codes, and 3,133 dish-allergen links**, and rerun the importer with stable counts. Check `R001` for the original IDs and verify that structured results omit raw restaurant descriptions.
- Create two eval users from identical inputs and verify that each token resolves its own profile through the MCP Commerce path. Check that invalid or expired tokens, wrong audiences, and tokens for deleted users receive `401`. Verify that services accept identity only through authenticated routes and that ownership checks block access to other users' carts and orders.
- Exercise same-dish filter intersection, profile and request allergens, every diet value, closed restaurants, exact ETA limits, budget limits, quantity increases, and a rejected swap that preserves the existing cart.
- Reject missing, expired, stale, cross-user, and replayed confirmations. Verify that edits and changed terms require a new preview and concurrent placement creates exactly one order. Check the ₹2,000 boundary and exercise the first and second approvals for an eligible high-value order.
- Pass timestamps at each transition to verify every simulator status. Confirm cancellation before the cutoff and rejection once the order is `OUT_FOR_DELIVERY`.
- Connect a Streamable HTTP MCP client to `/mcp` with an eval token. Check the required schemas and per-user operation. Run Genie's multi-turn cart edit and explicit approval flow, then run the organiser intents end to end and report success, constraint violations, average tool calls, latency, and measured or estimated cost.
- Observe live tool and reply events before the chat stream closes. Verify that checkout waits for validation and that the order tracker receives owner-scoped updates until the order is delivered or cancelled.
- Save a mild-food preference using a Commerce login JWT and verify it guides a later chat for the same user. Verify that the memory routes isolate accounts, stale writes fail, and clearing the summary removes its hints from later suggestions.
- With group ordering enabled, join with a valid invite and reject expired or revoked invites. Verify that a vegetarian host and a non-vegetarian guest can add dishes that fit their respective diets. Test ownership of member lines, contributor allergen exclusions, host allergen exclusions across the cart, host-only approval, stale previews after edits, and one resulting host-owned order under concurrent placement.
- With ranking enabled, verify that fixed time and weather can reorder eligible candidates, that a provider timeout returns time-only results, and that no excluded candidate enters either result.
