# Twiggy Genie high-level design

Twiggy Genie exposes Commerce APIs through Spring Cloud Gateway. User, Catalogue, and Ordering run as independent Spring Boot services. Genie hosts the React UI, chat API, and FastMCP endpoint in one Python service. Local Compose uses Spring Cloud Config Server and Eureka. The Vercel configuration supplies service addresses through private bindings.

This document is the HLD for the current implementation of the [challenge brief](problemStatement.md). The [LLD](LLD.md) describes contracts and state changes. The [database design](database%20design.md) covers the service schemas. The [backend build plan](plan.md) records the implementation sequence.

## System diagram

```mermaid
flowchart LR
    Web["Genie · React and Vite"] -->|"Chat and tracking SSE · group chat WebSocket"| Python["FastAPI · Genie and LangChain"]
    Client["External MCP client"] -->|"Bearer · Streamable HTTP at /mcp"| MCP["FastMCP · same Python service"]
    Python -->|"Same typed tools"| MCP
    Python -->|"Profile, auth, tracking and UI APIs"| Gateway["Spring Cloud Gateway"]
    MCP -->|"User bearer · Commerce REST"| Gateway
    Python -->|"Rate-limited model calls"| Gemini["Gemini API"]
    Python -->|"Current conditions for a coarse location"| Weather["Open-Meteo"]
    Internal["Private service network"]
    Gateway -->|"Verified actor · destination credential"| Internal
    Internal --> User["User service"]
    Internal --> Catalogue["Catalogue service"]
    Internal --> Ordering["Ordering service"]
    Ordering -->|"Current profile"| User
    Ordering -->|"Dish facts and availability"| Catalogue
    User --> UserDb[("twiggy_users")]
    Catalogue --> CatalogueDb[("twiggy_catalogue")]
    Ordering --> OrderingDb[("twiggy_ordering")]
    Gateway -.-> Config["Private Spring Cloud Config Server"]
    User -.-> Config
    Catalogue -.-> Config
    Ordering -.-> Config
    Config --> ConfigFiles["Non-secret config files"]
    Gateway -.->|"Resolve Spring service IDs"| Eureka["Private Eureka Server"]
    User -.-> Eureka
    Catalogue -.-> Eureka
    Ordering -.-> Eureka
```

The private network represents authenticated service-to-service HTTP calls. Dotted links apply to local Compose and show startup configuration, Eureka registration, and instance lookup. Each data-owning Spring service manages its database and migrations. See the [database design](database%20design.md) for relationships and constraints.

The `cloud` profile activates centralized configuration and discovery for the integrated Spring stack. Ordering loads the verified user's current profile and fetches Catalogue quotes before committing a cart change or checkout. In the Compose topology, Spring business services, Config Server, and Eureka remain on the Docker network. The host publishes Gateway and Genie on loopback. [Compose definition](compose.yaml) · [Integrated setup](README.md#run-the-integrated-spring-stack)

## Service responsibilities

| Component | Responsibilities | Data owned |
| --- | --- | --- |
| **Spring Cloud Gateway** | Commerce routing, validation of User-issued bearers, and destination-specific credentials. Compose resolves routes with Eureka. Vercel uses bound service URLs. | Route and authentication rules |
| **Spring Cloud Config Server** | Private startup configuration for the gateway and Spring services | Shared and per-service non-secret settings in a versioned configuration directory |
| **Eureka Server** | Private service discovery for the gateway and Spring callers | Running Spring service registrations and instance addresses |
| **User** | Signup, login, evaluator token issuance, personal MCP token management and verification, delivery profiles, and preference memory | Users, password and personal token hashes, personal token expiration, addresses, diets, budgets, allergen exclusions, and user-scoped chat summaries |
| **Catalogue** | JSON import, restaurant and menu queries, canonical allergen codes, structured dish facts, and delivery estimates | Restaurants, dishes, allergen codes, and dish-to-allergen relationships |
| **Ordering** | Cart and group edits, current policy validation, checkout previews, order placement, simulation, and cancellation | Carts, cart constraints, confirmations, orders, purchased line snapshots, group membership, and invite digests |
| **FastMCP and Genie** | Per-user MCP authentication, typed tools, language orchestration, incremental chat and delivery events, and approval prompts | Per-process weather and Gemini availability state. User and Ordering retain the durable state. |
| **Genie web app** | React interface in `Frontend/` for signup and login, delivery coordinates, streaming messages, tool calls, and the live cart. FastAPI serves the build from `Frontend/dist`. | Browser UI state |

## Main request flows

1. **Identity and evaluation.** Login yields a one-hour HS256 bearer. The public `POST /api/eval/token` route creates a fresh evaluator profile and returns a bearer for `/mcp`. FastMCP verifies the bearer and forwards it to Gateway. Evaluator scope covers profile reads, catalogue queries, and their own MCP cart and order operations. Gateway authenticates the caller and forwards a verified actor ID to business routes using the destination service's credential.
2. **Shared MCP path.** External assistants and Genie use the same typed ordering tools over `/mcp`. Genie uses the in-process MCP transport in its default configuration. Gemini through LangChain interprets requests and writes replies where needed. Deterministic handlers cover actions such as greetings, clear cart commands, and checking an active delivery limit. Gemini receives structured results without raw restaurant descriptions or service credentials.
3. **Order placement.** Ordering re-reads current profile and catalogue data and binds the preview to the caller, cart and profile revisions, quoted terms, and expiration. Genie shows that preview and waits for an explicit approval. Totals above ₹2,000 require a second approval with a new ID. Ordering revalidates the latest terms, then consumes the final confirmation and creates one order in a local transaction. A separately approved exception can exceed the saved default budget while an explicit cart cap still applies.
4. **Preference memory (G2).** Genie reads compact per-user preference summaries from User and recent delivered personal orders from Ordering. It combines those hints with catalogue results, meal time, and weather for suggestions. The browser keeps up to 12 recent messages for follow-ups. Commerce enforces the current profile and cart constraints. [Memory design](LLD.md#preference-memory-g2)
5. **Personal assistant connection.** A signed-in user manages one personal MCP token. User Service returns the secret once and stores its digest and expiry. FastMCP uses Gateway's `/api/mcp/session` for authentication, and Gateway rechecks active personal tokens on eligible routes. Rotation and revocation take effect on subsequent requests. Eligible profile changes through Genie or MCP have a separate confirmation flow. [Assistant setup](README.md#connect-your-twiggy-account-to-an-assistant)

## Chat and order streams

```mermaid
flowchart LR
    Genie["Genie Python backend"] -->|"Poll through Gateway"| Ordering["Ordering status API"]
    Genie -->|"POST /genie/chat · SSE"| Chat["Genie web chat"]
    Genie -->|"GET /genie/orders/{id}/events · SSE"| Chat
```

**G1.** Genie forwards tool events, dish cards, cart snapshots, and approval prompts as each becomes available. The web app shows active tool progress and renders validated Gemini sentences as they arrive. Checkout wording is validated as a complete reply before it is sent. FastAPI returns `text/event-stream` directly to React.

**G3.** Genie checks ownership through Gateway, emits the current order, polls every five seconds, and pushes changed order snapshots to the chat and Orders page. Ordering derives each status from the simulator clock. The stream closes when the order ends, the client disconnects, or its bounded connection reaches its deadline. `track_order` reads the same status API on demand. [Tracking details](LLD.md#checkout-and-tracking)

## Implemented bonus features

- **Group orders.** Ordering owns shared carts, members, and expiring invite links. The host starts a group for one restaurant and one delivery address. Friends sign in and join through the Genie React flow, then edit their own lines. Ordering verifies membership before fetching dietary policies from User Service. Each contributor's diet and allergen exclusions apply to their own lines. The host's allergen exclusions also apply across the cart. Ordering attaches the final order to the host and applies the standard confirmation rules.
- **Group chat.** React posts messages over HTTP and receives committed messages over an authenticated WebSocket to Genie. Ordering stores the transcript in PostgreSQL. Genie wakes connected clients after a local write and checks PostgreSQL through Ordering for messages from other instances. Reconnecting clients resume from their last message ID.
- **Group suggestions.** Genie answers food questions and `@Genie` mentions using the group's menu through Gateway. It filters shared suggestions against everyone's current policies and applies the intended member's policy to individual suggestions. Both paths apply the host's allergen exclusions. A broad individual request can return several eligible dishes with separate confirmation actions for the addressed member. Ordering checks the current policies again for each dish the member accepts.
- **Time-of-day and weather suggestions.** On an empty signed-in chat, Genie reads the user's profile, preference hints, recent delivered orders, and eligible Catalogue results. It ranks up to three dishes using those facts, current Open-Meteo conditions, and meal time. Genie also exposes `get_local_weather` for conversational recommendations. Weather requests use coarse coordinates and a five-minute process cache. If the provider is unavailable, the panel still uses preferences and meal time. [Welcome suggestions](README.md#weather-aware-welcome-suggestions)
- **Voice ordering and Hinglish.** Browser speech recognition fills an editable transcript. The user sends text through `/genie/chat` with an optional response language, and the same MCP tools handle the request. Browser speech synthesis reads a completed reply on demand. A sent approval still needs a valid signed cart preview. [Voice setup](README.md#voice-ordering-and-hinglish)

The required MCP tools and personal checkout work when the weather provider is unavailable. [Bonus requirements](problemStatement.md#bonus)

## Persistence and deployment

- **Personal PC and local Compose.** Start Config Server and Eureka on known private addresses before the integrated Spring applications. The applications fetch settings by application name and profile. User, Catalogue, and Ordering register in Eureka, and Gateway uses explicit routes such as `lb://catalogue-service`. Standalone Catalogue can use local settings with discovery disabled. The optional HTTPS configuration exposes Gateway through Caddy. [Compose definition](compose.yaml) · [Compose HTTPS configuration](deploy/docker/compose.https.yaml)
- **Vercel.** The repository defines five HTTP containers. The four Java applications use the `vercel` profile with discovery and Config Server disabled. Vercel binds Genie to Gateway, Gateway to the three Commerce services, and Ordering to User and Catalogue. Its rewrites send `/api/*` to Gateway and `/`, `/genie`, `/genie/*`, `/health`, and `/mcp` to Genie. [Project config](vercel.json) · [Vercel setup](deploy/vercel/GITHUB-DEPLOYMENT.md) · [Vercel service bindings](https://vercel.com/docs/services/bindings)
- **Runtime credentials.** User signs JWTs with `TWIGGY_JWT_SECRET`. Gateway, User, and Python verify the relevant token claims using the same runtime secret. Gateway authenticates itself to each Commerce service with that service's own key. Ordering uses a separate key for private User profile and Catalogue quote requests. Runtime environment variables supply keys and database credentials. Config Server files contain configuration and secret references. [Credential setup](README.md#runtime-credentials)
- **Neon PostgreSQL.** User, Catalogue, and Ordering own separate Neon databases. Flyway applies PostgreSQL migrations at startup. The Catalogue seed job imports the organisers' IDs or an explicitly selected fixture directory. No runtime requests write to another service's database. [Database design](database%20design.md)
- **Service boundaries.** Reference another service's records by stable IDs such as `user_id`, `dish_id`, and `order_id`. Enforce foreign keys within each service's database. Services read another domain's current data through its API and keep immutable snapshots where needed, such as purchased dish names, unit prices, and delivery address on an order.
- **Scaling.** FastMCP uses stateless HTTP and Ordering keeps checkout state and timing in PostgreSQL. Each Genie process limits Gemini calls to three in flight and 60 starts per minute by default. It allows one safe retry for a transient failure and opens a circuit after four consecutive transient failures for a 30-second cooldown. Shared provider quotas must account for traffic across replicas. Each open tracking stream polls independently. [Gemini configuration](mcp_server/.env.example)

## Data model

The diagram shows the main foreign-key relationships within the User, Catalogue, and Ordering databases. Stable IDs carry references across service APIs. [Migrations and table details](database%20design.md)

```mermaid
erDiagram
    USERS ||--o| USER_PROFILES : has
    USERS ||--o| USER_CREDENTIALS : authenticates
    USERS ||--o| USER_MCP_TOKENS : issues
    USERS ||--o{ USER_CHAT_SUMMARIES : owns
    USER_PROFILES ||--o{ PROFILE_ALLERGENS : excludes
    RESTAURANTS ||--o{ DISHES : serves
    DISHES ||--o{ DISH_ALLERGENS : lists
    ALLERGENS ||--o{ DISH_ALLERGENS : classifies
    CARTS ||--o{ CART_ITEMS : contains
    CARTS |o--o{ CHECKOUT_CONFIRMATIONS : previews
    GROUP_CARTS ||--o{ GROUP_CART_MEMBERS : has
    GROUP_CART_MEMBERS ||--o{ GROUP_CART_ITEMS : selects
    GROUP_CARTS ||--o{ GROUP_CHAT_MESSAGES : records
    GROUP_CARTS |o--o{ CHECKOUT_CONFIRMATIONS : previews
    CHECKOUT_CONFIRMATIONS ||--o| ORDERS : authorizes
    ORDERS ||--o{ ORDER_ITEMS : snapshots
```

A confirmation references exactly one personal or group cart and keeps its quote, revision, and expiry. Each placed order consumes a single confirmation and stores purchased dish and delivery snapshots. Group chat messages can store an addressed member and up to three suggested dish IDs. Selecting a suggestion uses the normal member cart update, which checks current preferences and group rules.

## Design decisions and trade-offs

| Decision | Consequence |
| --- | --- |
| Independent Spring Boot services and service-owned databases | Catalogue, User, and Ordering can be developed and deployed separately. Integration tests must cover service failures, and deployment needs separate configurations. |
| Private Config Server and Eureka in Compose, private bindings on Vercel | Compose starts both infrastructure services before the Spring clients. Vercel supplies service URLs for the caller's deployment. Both environments keep Gateway's route authorization and each service's credential checks. |
| Cart, confirmation, and order in Ordering | Checkout can atomically consume one confirmation and create one order. User and Catalogue reads remain outside that transaction, so Ordering records the validated facts and checks the cart revision again before committing. |
| Synchronous profile and catalogue reads at checkout | Order rules use authoritative data. If a dependency is unavailable, checkout returns a retryable error and leaves the confirmation unused. |
| Straight-line travel estimate and city locations for eval profiles | The delivery estimate is reproducible from the supplied coordinates and works for the judge's city-only profiles. Delivery times are simulated estimates. |
| Preference summaries and delivered orders | Genie can suggest a usual or a remembered preference while using current Commerce rules for eligibility and placement. |
| Personal MCP token checked on each request | Expiry and revocation take effect without waiting for a cache to refresh. Authentication for these tokens depends on User Service availability. |
| SSE tracking backed by status polling | Genie pushes changes from the existing owner-scoped status API. Each open tracking stream adds periodic reads. |
| Group carts owned by Ordering | Checkout stays in one service transaction. Shared edits add membership, invite expiry, and revision checks. |
| Durable group chat with WebSocket delivery | Members can reconnect and resume from their last message ID. Genie wakes local listeners on writes and polls Ordering to catch messages from other instances. |
| Time and weather used for ranking | Genie can adjust suggestions using the current city context. Weather availability affects ranking only. |
| Process-local Gemini admission | Slow or failing model calls use bounded concurrency, wait time, and retries. An additional Genie instance has its own limits. |

## Verification

Use the documented local Compose checks to verify account isolation, live MCP tool schemas, catalogue filters, confirmation handling, and Genie streaming. The dataset evaluator reports the measured outcome for each supplied intent. The README records the fixture, environment, and metrics for completed runs. [Evals and results](README.md#evals)

The Vercel profiles and MCP smoke flow passed on loopback. Hosted verification requires the production URL and a fresh, signed-out browser session. [Hosted verification steps](deploy/vercel/GITHUB-DEPLOYMENT.md#6-verify-the-hosted-app)
