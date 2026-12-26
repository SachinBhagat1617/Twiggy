# Twiggy Genie high-level design

Twiggy Genie exposes a single Commerce API through Spring Cloud Gateway. Behind it, User, Catalogue, and Ordering are independently deployable Spring Boot services. A private Spring Cloud Config Server serves their shared configuration, and a private Eureka Server registers their running instances. A separate Payment service supports an optional Razorpay Test Mode demonstration after an order has been placed.

This is the proposed architecture for the [challenge brief](problemStatement.md). See the [low-level design](LLD.md), [database design](database%20design.md), and [backend build plan](plan.md) for the contracts, tables, and implementation order.

## System diagram

```mermaid
flowchart LR
    Web["Genie web app · React"] --> Gateway["Public Spring Cloud Gateway"]
    Client["External MCP client"] -->|"Streamable HTTP"| Gateway
    Gateway -->|"/api/chat and /mcp"| Python["Genie chat + FastMCP"]
    Python -->|"Private MCP verification and profile lookup"| User
    Python -->|"Authenticated Commerce calls"| Internal["Private service network"]
    Gateway -->|"Auth and Commerce REST"| Internal
    Internal --> User["User service"]
    Internal --> Catalogue["Catalogue service"]
    Internal --> Ordering["Ordering service"]
    Internal --> Payment["Optional Payment service"]
    Catalogue -->|"Current profile for filtering"| User
    Ordering -->|"Current profile"| User
    Ordering -->|"Dish facts and availability"| Catalogue
    Payment -->|"Owned order and total"| Ordering
    Payment -->|"Test Mode"| Razorpay["Razorpay"]
    User --> UserDb[("twiggy_users")]
    Catalogue --> CatalogueDb[("twiggy_catalogue")]
    Ordering --> OrderingDb[("twiggy_ordering")]
    Payment --> PaymentDb[("twiggy_payments")]
    Gateway -.-> Config["Private Spring Cloud Config Server"]
    User -.-> Config
    Catalogue -.-> Config
    Ordering -.-> Config
    Payment -.-> Config
    Config --> ConfigFiles["Non-secret config files"]
    Gateway -.->|"Resolve Spring service IDs"| Eureka["Private Eureka Server"]
    User -.-> Eureka
    Catalogue -.-> Eureka
    Ordering -.-> Eureka
    Payment -.-> Eureka
```

The private network represents direct, authenticated service-to-service HTTP calls. Dotted links show startup configuration and Eureka registration or lookup. Eureka resolves service instances. Request traffic goes to the resolved service. Each data-owning Spring service manages its database and migrations. See the [database design](database%20design.md) for relationships and constraints.

The local Spring stack implements Config Server, Eureka, and Gateway routes for User, Catalogue, and Ordering. The `cloud` profile starts each Commerce service with centralized configuration and registry registration. Ordering uses Eureka to load the verified user's current profile and to fetch Catalogue quotes before committing a cart change or checkout. Use the [integrated setup](README.md#run-the-integrated-spring-stack) to start these applications.

## Service responsibilities

| Component | Responsibilities | Data owned |
| --- | --- | --- |
| **Spring Cloud Gateway** | Public routing, validation of User-issued bearer tokens, Eureka-backed routes for Spring services, and forwarding of MCP and chat streams | Route and authentication rules |
| **Spring Cloud Config Server** | Private startup configuration for the gateway and Spring services | Shared and per-service non-secret settings in a versioned configuration directory |
| **Eureka Server** | Private service discovery for the gateway and Spring callers | Running Spring service registrations and instance addresses |
| **User** | Signup, login, token issuance, `POST /api/eval/token`, delivery profiles, and optional chat memory | Users, password hashes, addresses, diets, budgets, allergen exclusions, and user-scoped chat summaries with preference hints |
| **Catalogue** | JSON import, restaurant and menu queries, canonical allergen codes, structured dish facts, and delivery estimates | Restaurants, dishes, allergen codes, and dish-to-allergen relationships |
| **Ordering** | Cart edits, current policy validation, checkout previews, order placement, simulation, and cancellation | Carts, cart constraints, confirmations, orders, and purchased line snapshots |
| **Payment** | Optional test checkout and payment verification for placed orders | Payment records, test provider references, amounts, and verified test status |
| **FastMCP and Genie** | Typed MCP tools, natural-language ordering, clarifying questions, streaming output, and approval prompts | Chat state as needed by the agent. Ordering owns cart and checkout state. |
| **Genie web app** | Location picker, streaming messages, tool-call trace, live cart, and optional test checkout UI | Browser UI state |

## Main request flows

1. **Identity and evaluation.** User handles signup and issues HS256 bearer tokens on login. The exact public `POST /api/eval/token` route creates a fresh test user from the evaluator profile. FastMCP will delegate MCP bearer verification to the private User endpoint `GET /internal/profiles/me`. User verifies the token and returns the current profile for its signed subject in one check. FastMCP uses that profile as the authenticated request context. Other Commerce calls use scoped service credentials and the verified actor.
2. **Shared MCP path.** External assistants call `/mcp` over Streamable HTTP. Genie chat uses a server-side MCP client and a User-issued MCP token for the signed-in user to call the same tools. FastMCP adapts each tool to the appropriate service and returns typed results. The model sees structured catalogue data and tool results. The services handle credentials in their runtime configuration or authenticated request context, and raw restaurant descriptions stay outside the model's input.
3. **Order placement.** Ordering reads authoritative profile and catalogue data, applies the guards, and previews the cart. A confirmation binds the user, cart revision, total, and expiration. Genie waits for an explicit approval and asks again above ₹2,000. At placement, Ordering commits the order and consumes the confirmation in one local transaction after revalidation.
4. **Test payment.** A user can choose a demo payment on an existing order. Payment reads the order total and ownership from Ordering, then uses the local mock provider or Razorpay Test Mode. Payment status is separate from delivery status. The required MCP ordering flow works independently of Payment.
5. **Optional preference memory (G2).** Genie asks User for recent chat summaries using the signed-in user's Commerce login JWT and combines their structured preference hints with completed orders from Ordering. The User service takes the owner from the verified JWT subject and stores one summary per user and conversation. Live profile rules and cart state remain authoritative for checkout. [G2 in the challenge brief](problemStatement.md#good-to-have)

## Optional live order tracking (G3)

```mermaid
flowchart LR
    Simulator["Ordering status worker"] --> Outbox["Ordering DB · status + outbox"]
    Outbox -->|"OrderStatusChanged"| Kafka["Kafka"]
    Kafka -->|"Subscribe to order events"| Genie["Genie Python backend"]
    Genie -->|"Authenticated SSE through Gateway"| Chat["React chat"]
```

The status worker uses the simulator clock to detect due changes even when nobody is polling. Ordering records each transition and its outbox event in one local transaction. The outbox publisher retries delivery to Kafka. Genie consumes events, drops duplicates or older versions, and sends each new status to the order owner's chat.

**SSE means Server-Sent Events.** React opens `GET /api/chat/orders/{orderId}/events` through the gateway. Genie checks ownership and keeps that HTTP stream open to send updates to the browser. React still sends user messages through `POST /api/chat`. Kafka stays on the internal service network.

The existing `track_order` tool reads `GET /api/orders/{orderId}` for on-demand status. Genie reads the same API when an SSE client reconnects. Checkout and tracking remain usable when live events are disabled or Kafka is unavailable. [G3 in the challenge brief](problemStatement.md#good-to-have)

## Optional bonus features

- **Group orders.** Ordering owns shared carts, members, and expiring invite links. The host starts a group for one restaurant and one delivery address. Friends sign in and join through the link, then edit their own lines. The host's diet and allergen restrictions apply to the entire cart, and each member's restrictions also apply to their own lines. The host reviews the combined total and confirms checkout. Ordering attaches the final order to the host and uses the same confirmation and placement rules as personal checkout. The group policy lookup is disabled until Ordering can verify membership.
- **Time-of-day and weather suggestions.** Genie ranks eligible Catalogue results using the delivery city's local time. If a weather provider is configured, Genie can use the city's current conditions as another ranking signal. If that lookup times out, time-of-day ranking still works. These signals are used per request. The Catalogue filters and Ordering guardrails still govern what can be suggested and ordered.

The required MCP tools and personal checkout work with both bonuses disabled. [Bonus requirements](problemStatement.md#bonus)

## Persistence and deployment

- **Configuration and discovery startup.** Start Config Server and Eureka on known private addresses before starting the integrated Spring applications. The applications fetch settings by application name and profile, and User, Catalogue, Ordering, and optional Payment register in Eureka. Standalone Catalogue can use local settings with discovery disabled. Gateway exposes the application routes only. [Spring Cloud Config Client](https://docs.spring.io/spring-cloud-config/reference/client.html) · [Eureka service discovery](https://docs.spring.io/spring-cloud-netflix/reference/spring-cloud-netflix.html)
- **Routing by service ID.** Gateway uses explicit routes such as `lb://catalogue-service` for the Spring services. Spring callers use service discovery and client-side load balancing for internal Commerce calls. Gateway forwards `/mcp` and `/api/chat` to the configured private Python address. FastMCP and Genie use environment-configured internal URLs. [Spring Cloud Gateway load-balanced routing](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/global-filters.html)
- **Runtime credentials.** Supply database connection settings and Razorpay secrets through each application's environment. User signs JWTs with `TWIGGY_JWT_SECRET`, and Gateway uses the same secret to validate Commerce tokens. FastMCP needs the private User verification URL and the scoped service credentials for its other calls. Keep the Config Server files limited to non-secret settings.
- **Neon PostgreSQL.** Use service-owned Neon databases for development and deployment. They can share one Neon project with service-scoped credentials. Flyway applies PostgreSQL migrations at startup. Import the Catalogue fixture after the migrations and verify checkout concurrency before deployment. [Database connection](plan.md#database-connection)
- **Service boundaries.** Reference another service's records by stable IDs such as `user_id`, `dish_id`, and `order_id`. Enforce foreign keys within each service's database. Services read another domain's current data through its API and keep immutable snapshots where needed, such as purchased dish names, unit prices, and delivery address on an order.
- **Scaling.** Gateway and FastMCP can run on multiple instances. Ordering keeps cart revisions, confirmations, and order timestamps in its database, so replicas derive the same status on reads. The optional live-tracking worker uses database state to avoid emitting a transition twice. The initial SSE demo uses one Genie subscriber.

## Design decisions and trade-offs

| Decision | Consequence |
| --- | --- |
| Independent Spring Boot services and service-owned databases | Catalogue, User, Ordering, and Payment can be developed and deployed separately. Integration tests must cover service failures, and deployment needs separate configurations. |
| Private Config Server and Eureka with a public Gateway | Config Server supplies startup settings. Eureka locates registered Spring instances by service ID. Gateway controls the public API routes. The two private infrastructure services start before the integrated stack, while local tests can use standalone settings. |
| Cart, confirmation, and order in Ordering | Checkout can atomically consume one confirmation and create one order. User and Catalogue reads remain outside that transaction, so Ordering records the validated facts and checks the cart revision again before committing. |
| Synchronous profile and catalogue reads at checkout | Order rules use authoritative data. If a dependency is unavailable, checkout returns a retryable error and leaves the confirmation unused. |
| Straight-line travel estimate and city locations for eval profiles | The delivery estimate is reproducible from the supplied coordinates and works for the judge's city-only profiles. Delivery times are simulated estimates. |
| Optional Razorpay Test Mode after placement | The demo can show success and failure for a sandbox payment. Judge orders and delivery simulation continue to work with Payment disabled. |
| Optional Kafka for status events and SSE for browser delivery | Ordering can publish changes asynchronously. The event worker, publisher, and Genie subscriber add deployment work, while the required REST and MCP flows stay independent. |
| Group carts owned by Ordering | Checkout stays in one service transaction. Shared edits add membership, invite expiry, and revision checks. |
| Time and weather used for ranking | Genie can adjust suggestions using the current city context. Weather availability affects ranking only. |

## Implementation sequence

Build Catalogue and verify the real seed on Neon PostgreSQL first. Add User and confirm the evaluator token contract. Build Ordering and its transaction tests across the service boundary. Start Config Server and Eureka for the integrated stack. Register the Spring services, connect Gateway and FastMCP, then run the Genie and evaluator flows. Add optional features after the required ordering flow passes. Start contextual suggestions with local time, then add the weather adapter and shared-cart workflow. [Backend build plan](plan.md)
