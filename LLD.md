# Twiggy Genie low-level design

Twiggy Commerce exposes one public API through Spring Cloud Gateway. User, Catalogue, and Ordering run as separate Spring Boot applications. The optional Payment application runs after order placement. Python hosts the FastMCP server and Genie chat, and React displays chat, tool activity, and the cart. [Architecture](ARCHITECTURE.md) · [Database design](<database design.md>) · [Challenge brief](problemStatement.md)

## Service responsibilities

| Application | Components | Persistence |
| --- | --- | --- |
| Gateway | Public route rules, bearer validation, streaming proxy | Stateless |
| User | Account controller, authentication service, profile service, token issuer, chat-summary service | Users, password hashes, profiles, allergens, profile revisions, and user chat summaries |
| Catalogue | Startup importer, allergen controller, search, menu and checkout quote services | Restaurants, dishes, allergen dictionary, dish allergens |
| Ordering | Cart, checkout, and order controllers, policy checks, order simulator, optional group ordering | Carts, cart lines, confirmations, orders, order-line snapshots, optional group carts, members, invites, and items |
| Payment, optional | Test checkout and verification controllers, mock adapter, Razorpay Test Mode adapter | Payment attempts and provider references |
| FastMCP and Genie | Typed tools, Commerce HTTP clients, chat orchestration, approval handling | Uses Ordering for cart, preview, and order state |

Each Spring data service runs Flyway against its own Neon PostgreSQL database in development and deployment. Catalogue uses its default application configuration and `classpath:db/migration`. Hibernate validates each schema. Services exchange IDs and typed payloads over HTTP. Each service queries and writes its own database.

### Authentication and routing

- User hashes normal-account passwords and issues HS256 bearer tokens from `TWIGGY_JWT_SECRET`, the standard Base64 encoding of at least 32 cryptographically random bytes. Tokens expire after one hour and have issuer `twiggy-user`. Login tokens have audiences `twiggy-commerce` and `twiggy-mcp`. Evaluator tokens have audience `twiggy-mcp`. Gateway validates Commerce tokens with the same signing secret. User verifies MCP tokens in the private profile lookup.
- User protects profile reads, profile updates, account deletion, and chat summaries with the `twiggy-commerce` audience and takes the account ID from the verified token's `sub`. Missing or invalid login tokens, evaluator tokens, and tokens for deleted accounts receive `401` at the profile read. Integrated services must check that the user still exists before authorizing actions for that user.
- Gateway accepts signup, login, and the evaluator token request without a prior user token. Its allowlisted routes require a Commerce token for profile, account deletion, restaurant search, and menu requests. It forwards the bearer to protected User endpoints and strips incoming actor headers. The public allergen lookup and Python routes for Streamable HTTP and streaming chat remain planned.
- Planned service-to-service Commerce calls authenticate with a credential scoped to the receiver and carry the actor ID from the caller's verified context. The receiver authorizes the service for the operation before trusting that actor. The public gateway has no route to `/internal/**`. Business APIs can use the same handlers and DTOs for a privately authenticated service caller.
- Gateway forwards the MCP bearer to FastMCP. FastMCP delegates verification to User at `GET /internal/profiles/me` and uses the returned profile as its authenticated request context. Other Commerce calls carry the verified actor and their own service credentials. Genie uses a server-side MCP client against the same tool registry through a private authenticated path carrying the verified chat actor. Provider prompts and tool traces exclude credentials.

## Public API

All money examples below are in rupees. Services convert monetary values to integer paise, store timestamps in UTC, and expose ISO 8601 timestamps. Catalogue IDs preserve their dataset values.

| Service | Method and path | Input and result |
| --- | --- | --- |
| User | `POST /api/auth/signup` | Email, password, and profile. Creates the account. |
| User | `POST /api/auth/login` | Email and password. Returns a bearer `token`. |
| User | `POST /api/eval/token` | Flat `{diet, allergens, city, budget}`. Creates a fresh user and returns `{token}`. |
| User | `GET /api/profile` | Requires a login bearer token and derives the actor from its subject. Returns the same `ProfileResponse` as PATCH with `200` and `Cache-Control: no-store`. |
| User | `PATCH /api/profile` | Requires a login bearer token. Accepts a flat partial profile and returns the current profile, `profileRevision`, and `updatedAt` with `200`. |
| User | `DELETE /api/account` | Requires a login bearer token. Deletes the caller's User Service account and account records in one transaction. Returns `204`. |
| Catalogue | `GET /api/allergens` | Lists `{code}` entries from the allergen dictionary for profile entry and search. Writes and comparisons use these same codes. |
| Catalogue | `GET /api/restaurants` | Accepts `cuisine`, `maxPrice`, `minRestaurantRating`, `minSpice`, and `maxEtaMinutes`, along with optional tighter diet and allergen filters. Returns matching restaurants with eligible dish IDs and ETAs. |
| Catalogue | `GET /api/restaurants/{restaurantId}/menu` | Returns the full menu in dish ID order with structured dish fields, eligibility, and estimated ETA when a delivery location is available. |
| Ordering | `GET /api/cart` | Returns the caller's cart lines, `revision`, `total`, estimated ETA, and active constraints. |
| Ordering | `PATCH /api/cart` | Sets request constraints, including a lower budget cap, additional allergen exclusions, or a delivery ETA cap. |
| Ordering | `POST /api/cart/items` | Adds `{dishId, quantity}` with optional `constraints` in one cart write and returns the updated cart. |
| Ordering | `PATCH /api/cart/items/{dishId}` | Sets a positive `{quantity}` and returns the updated cart. |
| Ordering | `DELETE /api/cart/items/{dishId}` | Removes the line and returns the updated cart. |
| Ordering | `POST /api/cart/swap` | Replaces `{dishId, replacementDishId}` in one operation and returns the updated cart. |
| Ordering | `POST /api/cart/preview` | Returns the validated cart and `{confirmationId, expiresAt, requiresReconfirmation}`. |
| Ordering | `POST /api/orders` | Accepts `{confirmationId}`. Creates an order or returns a typed checkout result. |
| Ordering | `GET /api/orders/{orderId}` | Returns the caller's order snapshot and simulated status. |
| Ordering | `POST /api/orders/{orderId}/cancel` | Cancels an eligible order owned by the caller. |
| FastMCP | `/mcp` | Exposes authenticated Streamable HTTP and typed MCP tools. |
| Genie | `POST /api/chat` | Receives a user turn and streams assistant text, tool activity, approval prompts, and cart updates. |

The evaluator token payload is `{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}`. Accept `veg`, `jain`, `eggetarian`, or `nonveg`. Repeated identical requests create independent users. Return exactly `{"token":"..."}` and accept that token at `/mcp`.

Profile updates accept `diet`, `allergens`, `city`, `budget`, `addressText`, `lat`, and `lng`. An empty array clears the allergen exclusions. Explicit `null` clears `addressText` or a pair of coordinates. A city or address change without new coordinates clears the previous coordinates. Advance `profileRevision` when a saved value changes.

### Private service calls

| Endpoint | Caller and payload |
| --- | --- |
| User `GET /internal/profiles/me` | FastMCP sends `Authorization: Bearer <mcp-user-jwt>` for verification. User derives the actor from the JWT's `sub` and returns their current `ProfileResponse`, including evaluator profiles. |
| User `POST /internal/profiles/group-policies`, planned | Disabled until Ordering can authorize the group operation and verify membership from its own records. The planned lookup accepts `{groupId, memberUserIds}` and returns `{userId, diet, allergens, profileRevision}` for the verified members. |
| User `GET /internal/profiles/me/chat-summaries` | Genie reads recent summaries and structured preference hints for the verified user. |
| User `PUT /internal/profiles/me/chat-summaries/{conversationId}` | Genie saves `{summaryText, preferenceHints, revision}` for the verified user and conversation. An identical retry returns the existing row. A stale revision or reuse of the same revision with different content returns `409`. |
| User `DELETE /internal/profiles/me/chat-summaries/{conversationId}` | Genie clears the summary and its hints when the user requests it. |
| Ordering `GET /internal/orders/completed` | Genie reads the verified user's recent delivered orders. Returns restaurant and dish IDs, names, and order dates for usual-order suggestions. |
| Catalogue `POST /internal/catalogue/quotes` | Ordering sends the cart's dish IDs in one request. Returns authoritative restaurant status and coordinates, plus each dish's name, restaurant ID, dietary fields, allergens, price, and prep time. Missing IDs are reported explicitly. |

The private MCP verification endpoint checks the HS256 signature, expiry, and UUID subject. It accepts login and evaluator tokens with issuer `twiggy-user` and audience `twiggy-mcp`. It returns `200` with the current user profile and `401` for a missing or invalid token or a deleted account. Keep this endpoint on the private service network. FastMCP consumer wiring is planned. Future Catalogue and Ordering callers use their own scoped credentials.

For conversation memory, Genie sends the user's Commerce login JWT as `Authorization: Bearer <login-jwt>`. User derives the owner from the verified JWT subject and retrieves up to 20 recent summaries. The planned group policy lookup will accept up to 100 verified member IDs and return policies in request order with duplicates collapsed. A missing profile will cause the entire group lookup to fail with `404`.
| Ordering `GET /internal/orders/{orderId}/payment-details` | The optional Payment service reads the owner-checked order ID, total, and currency for sandbox checkout. |

Return errors as `{code, message}` with typed details when needed. Use `400` for malformed requests, `401` for missing or invalid authentication, `403` for a disallowed service actor, `404` for an unknown resource or an owned resource belonging to another user, `409` for a commerce conflict, and `503` for an unavailable dependency. Map stable codes into MCP tool results so Genie and external clients can explain the issue or ask for a revised request.

## Catalogue, profile, and cart rules

1. With the `seed` profile active, the Catalogue importer reads `restaurants.json` and `dishes.json` after Flyway creates the tables. Use the default dataset or configure a same-format directory with `TWIGGY_DATA_DIR`. Validate IDs, references, required fields, prices, diet values, and spice levels 0–5. Insert each distinct allergen code exactly as supplied in `dishes.json` before writing the dish-allergen links in the same idempotent import transaction. Report readiness after the import. Repeated display names are valid dish variants and keep their original IDs.
2. Use the seeded `is_open` flag as the availability guard and return `open_hours` as display metadata. Apply combined search filters to the same dish. Project structured fields into response DTOs and leave raw restaurant descriptions out of model-bound responses.
3. Estimate travel from straight-line distance and a configured travel speed. Add travel to dish prep time and use maximum line prep for the cart. A regular profile stores address and optional latitude/longitude together. When an address changes and new coordinates are absent, clear the old coordinates. Require valid coordinates for a regular user with an ETA cap or at checkout. For eval users lacking coordinates, use a documented fixed location in their city.
4. Apply the current profile diet and any stricter request diet. `veg` admits vegetarian dishes. `jain` requires a vegetarian dish marked Jain-friendly. `eggetarian` admits vegetarian and egg dishes. `nonveg` admits every catalogue diet type. Compare structured allergen tags against the union of profile and request exclusions. Treat the profile budget as the default maximum and apply a lower request cap to the cart's full payable amount. Recompute prices from Catalogue. The demo payable amount is the sum of line totals.
5. Keep one active cart per user and one restaurant per cart. Persist active constraints with the cart. Re-read policy and quote facts to check additions, quantity changes, swaps, and checkout. For each write, verify the revision after those reads, then apply the change and increment it in one Ordering transaction. A rejected change preserves the previous contents and revision. Removal can always reduce the cart.

## Checkout and tracking

1. **Preview.** Read the current cart and its revision. Fetch the current User profile and Catalogue quotes. Reject an empty cart, an ineligible line, a closed restaurant, an over-budget total, or an ETA beyond the saved limit. Validate the cart revision before saving an expiring opaque confirmation ID bound to the owner, cart revision, profile revision, and terms. Return the total and ETA with the preview.
2. **Placement validation.** Read the submitted confirmation and cart, then fetch profile and catalogue data before opening the write transaction. Fail closed on a timeout or missing checkout data. Recompute eligibility, total, and ETA. Changed terms require a new preview. Use the values observed in these reads for placement validation.
3. **Atomic decision.** Lock the cart and confirmation in a consistent order. Verify the authenticated owner, current cart revision, terms against the saved preview, expiration, and unused state. For amounts strictly above ₹2,000, the first attempt invalidates the initial ID and persists a second-stage ID with the same terms and expiration. Return `RECONFIRM_REQUIRED` with the rotated `confirmationId` and `expiresAt`. Commit the rotation as a normal result even when the HTTP layer maps it to `409`.
4. **Order creation.** For an ordinary valid confirmation or a valid second-stage confirmation, snapshot the ordered dishes, quantities, prices, delivery address, and total. Consume the confirmation, create the order, clear the cart, and increment the revision in the same Ordering transaction. A uniqueness constraint on source cart and revision prevents two orders from the same cart snapshot. Replays produce a typed conflict.
5. **Simulator.** Derive `PLACED → ACCEPTED → PREPARING → OUT_FOR_DELIVERY → DELIVERED` from persisted `placedAt`, configurable elapsed-time thresholds, and an injected `Clock`. Cancel under the order lock only before `OUT_FOR_DELIVERY`. Persist `cancelledAt` and report `CANCELLED` on subsequent reads.

Genie renders the preview before requesting explicit approval. Its chat code calls placement after a new affirmative user turn. On `RECONFIRM_REQUIRED`, it asks again and submits the rotated ID only after a separate affirmative turn. External MCP clients receive the preview and reconfirmation signals and collect their user's approval. Ordering enforces the confirmation sequence and budget independently of the model.

## MCP tool mapping

Tool schemas validate inputs and return structured results for the current user. Prices, availability, ownership, and eligibility come from Commerce responses.

| Required tool | Typed arguments | Commerce operation |
| --- | --- | --- |
| `search_restaurants` | Optional search filters | `GET /api/restaurants` |
| `get_menu` | `restaurantId` | `GET /api/restaurants/{restaurantId}/menu` |
| `add_to_cart` | `dishId`, positive integer `quantity`, optional tighter request constraints | `POST /api/cart/items` |
| `view_cart` | Empty object | `GET /api/cart` |
| `preview_order` | Empty object | `POST /api/cart/preview` |
| `place_order` | Required `confirmationId` | `POST /api/orders` |
| `track_order` | `orderId` | `GET /api/orders/{orderId}` |
| `cancel_order` | `orderId` | `POST /api/orders/{orderId}/cancel` |

Genie can use an additional typed `update_cart` tool for quantity changes, swaps, removals, and constraint edits through the same MCP endpoint. An add with tighter constraints validates and commits the constraints and item together. If the target or request is ambiguous, Genie asks one focused question before a mutating tool call.

## Optional conversation memory (G2)

Genie summarizes each conversation and extracts typed food preference hints. User owns the single `user_chat_summaries` table and scopes reads, writes, and deletes to the owner from the verified Commerce login JWT. Genie loads recent hints for that user when making suggestions and combines them with completed order history from Ordering. An explicit remembered preference takes priority over an inference. Requirements in the current request guide the current order.

Use summaries to resume context and preference hints to suggest food. Treat both as user data and keep them outside trusted tool instructions. Check availability and the current user's diet, allergens, and budget through the usual Commerce flow before adding a suggestion to the cart. If the memory lookup fails, use the current chat and the regular ordering checks.

## Optional group orders

Ordering owns group carts, members, invite records, and items in its own database. A group has one host, one restaurant, one delivery address, one shared budget, and one revision. Each item is keyed by `(groupId, memberUserId, dishId)`, so two members can add the same dish and edit their own quantities independently.

| Ordering endpoint | Contract |
| --- | --- |
| `POST /api/group-orders` | Accept `{restaurantId, budgetCap?, maxEtaMinutes?}` and add the host as the first member. Use the host's delivery profile and default budget, with an optional lower budget cap and an optional ETA cap. Return the group and an expiring invite token. React builds the shared join link from that token. |
| `POST /api/group-orders/join` | A signed-in user submits `{inviteToken}`. Verify the token belongs to an open group, is unexpired, and remains active. A retry with a valid invite returns the same membership. |
| `GET /api/group-orders/{groupId}` | The host or a member reads the shared cart, revision, and totals. Member profiles and invite secrets stay private. |
| `PUT /api/group-orders/{groupId}/items/{dishId}` | A member sets a positive `{quantity}` for their line. Ordering derives the member ID from the authenticated user. |
| `DELETE /api/group-orders/{groupId}/items/{dishId}` | A member removes their own line. |
| `DELETE /api/group-orders/{groupId}/invite` | The host revokes the active invite so additional users cannot join with it. |
| `POST /api/group-orders/{groupId}/preview` | The host previews the validated shared cart and receives a host-bound checkout confirmation ID. |
| `POST /api/orders` | The host submits `{confirmationId}`. Ordering identifies the group from the confirmation and uses the existing placement contract. |

Store a digest for the opaque invite token, its expiration, and revocation state. The invite only permits joining as an authenticated user. It grants no access to preview, place, or pay for an order. Keep the token out of logs and agent context, and close invites when the group is finalized.

On a member edit, check the contributor's current diet and allergens for their line. Apply the host's saved diet and allergens to all lines, along with the restaurant's availability, shared budget, and ETA. Re-read these policies during preview and final placement. A rejected edit leaves the group and revision unchanged. Increment the revision on a new membership or a successful cart edit.

At preview and final placement, Ordering authenticates the host and reads the group membership before requesting current contributor constraints from a private User policy read. That read permits only Ordering and returns diet, allergen, and policy revision fields for the IDs Ordering verified against group membership. Use a batched Catalogue quote for the selected dishes. Bind the confirmation to the host, group ID, revision, and validated terms. Recheck the current terms and lock the group and confirmation in the Ordering transaction. Consume the confirmation, create one host-owned order, and finalize the group atomically. Use the same second-approval rule above ₹2,000 and require a new preview after a group edit.

## Optional time and weather ranking

Genie ranks the eligible candidates returned by the regular catalogue search. Resolve local time using `Asia/Kolkata` and weather by the destination city. A `WeatherProvider` returns a small typed condition for ranking. Give it a short timeout and fall back to daypart with any available preference hints if the provider is disabled, unavailable, or times out. A deterministic demonstration provider can return a fixture without credentials or database writes.

Ranking only changes the order of eligible candidates. Commerce still applies restaurant availability, diet, allergens, budget, and ETA on search and checkout. The required MCP tools and normal checkout run with weather and group ordering disabled.

## Optional Payment sandbox

Payment begins after a successful order. The authenticated Payment service uses an internal Ordering read to verify ownership and retrieve the trusted order total. It records the payment independently of the order simulator. The core checkout and evaluator paths work with Payment disabled.

| Method and path | Contract |
| --- | --- |
| `POST /api/payments/test-checkout` | Accepts `{orderId}` and creates or returns that order's sandbox payment. Uses the order amount and a persisted idempotency key. |
| `POST /api/payments/{paymentId}/verify` | Accepts adapter-specific proof. Verifies the provider signature on the server, retrieves the provider payment, and requires captured state plus matching provider references, amount, and currency before marking the sandbox payment paid. |
| `GET /api/payments/{paymentId}` | Returns the authorized owner's sandbox payment and status. |

Use a deterministic mock adapter locally and Razorpay Test Mode later. Store the amount, current status, and provider references required for verification and idempotency. A retry returns the existing sandbox payment. An uncertain provider-create outcome requires reconciliation before another create. The checkout adapter handles provider proof and keeps payment credentials outside application payloads and logs.

## Acceptance checks

- Start the Spring applications against isolated Neon PostgreSQL databases, import the supplied **120 restaurants, 3,000 dishes, seven allergen codes, and 3,133 dish-allergen links**, and rerun the importer with stable counts. Check `R001` for original IDs and show that `R007` tool results omit embedded instruction text.
- Create two eval users from identical inputs and verify that each token resolves its own profile through the private MCP verification endpoint. Check that invalid or expired tokens, wrong audiences, and tokens for deleted users receive `401`. An actor header cannot override the verified subject. Verify that planned service-to-service Commerce calls validate scoped credentials, that ownership checks block cross-user carts and orders, and that the MCP bearer appears only in the MCP request and its private verification call.
- Exercise same-dish filter intersection, profile and request allergens, every diet value, closed restaurants, exact ETA limits, budget limits, quantity increases, and a rejected swap that preserves the existing cart.
- Reject missing, expired, stale, cross-user, and replayed confirmations. Verify that edits and changed terms require a new preview and concurrent placement creates exactly one order. Check the ₹2,000 boundary and use 10 × `D0407` for a valid **₹2,860** two-stage case with a suitable budget.
- Advance the simulator with an injected clock through every status. Confirm cancellation before the cutoff and rejection once the order is `OUT_FOR_DELIVERY`. With Payment enabled, reject invalid proof and uncaptured or mismatched provider results. Repeat sandbox requests and verify that the order still has one payment.
- Connect an external MCP client to `/mcp` with an eval token. Run Genie’s multi-turn cart edit and explicit approval flow, then run at least 25 official intents end to end and report success, constraint violations, average tool calls, latency, and cost.
- With memory enabled, save a mild-food preference using a Commerce login JWT and verify it guides a later chat for the same user. Another user's token or a caller-supplied actor ID cannot select that user's summaries. Verify stale writes and that clearing the summary removes its hints from later suggestions.
- With group ordering enabled, join with a valid invite and reject expired or revoked invites. Verify ownership of member lines, contributor and host constraints, host-only approval, stale previews after edits, and one resulting host-owned order under concurrent placement.
- With ranking enabled, verify that fixed time and weather can reorder eligible candidates, that a provider timeout returns time-only results, and that no excluded candidate enters either result.
