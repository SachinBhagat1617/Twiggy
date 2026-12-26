# Twiggy Genie

Twiggy Genie is a hackathon project for ordering food through an MCP-capable assistant or Twiggy’s own web chat. A request like “Find me something spicy and vegetarian under ₹300, with no peanuts, that arrives in 30 minutes” should produce a cart that respects those constraints and an order preview the user can approve.

**Project status:** Catalogue, User, and Ordering are available through the local Spring Cloud stack. MCP, Genie chat, a public deployment, and eval results are pending.

## Architecture

| Component | Stack | Responsibility |
| --- | --- | --- |
| API gateway | Spring Cloud Gateway | Public entry point for authentication and routing |
| Central config | Spring Cloud Config Server | Non-secret settings from [`config-repo/`](config-repo/) |
| Service discovery | Eureka | Locates registered Spring services for the gateway |
| User service | Spring Boot, Flyway | Accounts, bearer tokens, delivery profiles, and eval users |
| Catalogue service | Spring Boot, Flyway | Dataset import, restaurant and menu search, allergen codes, and ETA estimates |
| Ordering service | Spring Boot, Flyway | Cart rules, checkout confirmations, order placement, and simulated tracking |
| Payment service | Spring Boot, mock provider and Razorpay Test Mode | Optional test payments for placed orders |
| MCP and chat backend | Python, FastMCP, FastAPI | Typed MCP tools over Streamable HTTP and Genie’s chat route, which calls those same tools |
| Genie web app | React | Streaming chat, readable tool calls, and a live cart |

Each Spring service owns its data in a dedicated Neon PostgreSQL database. Ordering binds an expiring confirmation ID to the user and cart revision. Genie asks for approval after showing the preview and asks again above ₹2,000.

See the [high-level design](ARCHITECTURE.md), [low-level design](LLD.md), [database design](database%20design.md), and [backend build plan](plan.md).

## Local setup

Use Java 21 and Maven. The Spring applications use Spring Boot 4.2.1 and Spring Cloud 2026.0.1. [Spring Cloud release compatibility](https://spring.io/blog/2026/12/18/spring-cloud-2026-0-1-has-been-released/)

1. Create an empty Neon PostgreSQL database for Catalogue. In Neon Console, open **Connect** and turn off **Connection pooling** to get the direct connection details.
2. Copy [`catalogueService/.env.example`](catalogueService/.env.example) to `catalogueService/.env` and fill in the connection values. Keep the filled-in file local.

```dotenv
SPRING_DATASOURCE_URL=jdbc:postgresql://YOUR_NEON_DIRECT_HOST/YOUR_DATABASE?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory
SPRING_DATASOURCE_USERNAME=YOUR_NEON_ROLE
SPRING_DATASOURCE_PASSWORD=YOUR_NEON_PASSWORD
```

3. Open the repository root in VS Code. In **Run and Debug**, choose **Run Catalogue**. The launcher loads `catalogueService/.env` and starts Spring Boot with the default configuration. Flyway creates the Catalogue tables, and Hibernate validates the schema. Seeding is off for this launch.

### Catalogue import

1. Stop any existing Catalogue run. In VS Code **Run and Debug**, choose **Seed Catalogue**. This launch uses the repository root, loads the same `catalogueService/.env`, and passes `--spring.profiles.active=seed`.
2. Wait for `Imported 120 restaurants and 3000 dishes`. The supplied fixture also creates **7 allergen codes** and **3,133 dish-allergen links**. Rerunning **Seed Catalogue** with the same fixture keeps the row counts stable.

The importer reads `restaurants.json` and `dishes.json` from [`data/twiggy_genie_v1`](data/twiggy_genie_v1). Set `TWIGGY_DATA_DIR` in `catalogueService/.env` to use a same-format dataset in another directory. The importer preserves the supplied IDs, verifies each dish's restaurant, and inserts the exact allergen codes before their links in the same transaction. Use a separate Neon development database or branch to try an unrelated catalogue. [Dataset field guide](data/twiggy_genie_v1/README.md)

### Read a menu

After seeding, start **Run Catalogue** and request `GET http://localhost:8081/api/restaurants/R001/menu`. The supplied fixture returns 25 dishes with their IDs, prices in rupees, preparation times, and allergen codes. An unknown restaurant ID returns `404` with `RESTAURANT_NOT_FOUND`.

### Search the catalogue

With **Run Catalogue** running after seeding, try this request. With the supplied fixture, expect restaurant `R001` with dish `D0021` and an estimated ETA of 10 minutes.

```http
GET http://localhost:8081/api/restaurants?city=Bengaluru&cuisine=South%20Indian&maxPrice=300&diet=jain&excludeAllergens=peanut&lat=13.04221&lng=77.61355&maxEtaMinutes=10
```

- `city`, `cuisine`, `maxPrice` in rupees, `minRestaurantRating`, and `minSpice` narrow the search.
- `vegType` matches one dish type (`veg`, `egg`, or `nonveg`). `diet` applies a dietary rule (`veg`, `jain`, `eggetarian`, or `nonveg`). `excludeAllergens` uses exact catalogue codes such as `peanut`.
- Supply `lat` and `lng` together for ETA. The estimate adds dish preparation time to straight-line travel time at a default speed of 20 km/h. `maxEtaMinutes` requires both coordinates.

The local endpoint applies caller-supplied filters to dishes from open restaurants. Trusted User profile enforcement and MCP integration are planned.

### Run User Service

1. Create a separate Neon database named `twiggy_users`. When creating `userService/.env` for the first time, copy [`userService/.env.example`](userService/.env.example). Fill in the direct JDBC URL, database username, and password for that database in `userService/.env`.
2. Set `TWIGGY_JWT_SECRET` to the standard Base64 encoding of at least 32 cryptographically random bytes. Reuse an existing generated secret. For a fresh clone, run this PowerShell block from the repository root to fill the placeholder in `userService/.env`. It keeps the other settings and writes the secret directly to the file. [Random number generation in .NET](https://learn.microsoft.com/dotnet/api/system.security.cryptography.randomnumbergenerator.getbytes)

   ```powershell
   $jwtSecretPath = (Resolve-Path -LiteralPath 'userService/.env').ProviderPath
   $jwtConfig = [System.IO.File]::ReadAllText($jwtSecretPath)
   $jwtEntries = [regex]::Matches($jwtConfig, '(?m)^TWIGGY_JWT_SECRET=([^\r\n]*)')
   if ($jwtEntries.Count -ne 1) {
     throw 'Expected one TWIGGY_JWT_SECRET entry in userService/.env'
   }
   if ($jwtEntries[0].Groups[1].Value -in @('', 'YOUR_BASE64_JWT_SECRET')) {
     $jwtSecretBytes = [byte[]]::new(32)
     $jwtRandom = [System.Security.Cryptography.RandomNumberGenerator]::Create()
     try {
       $jwtRandom.GetBytes($jwtSecretBytes)
     } finally {
       $jwtRandom.Dispose()
     }
     $jwtSecretLine = 'TWIGGY_JWT_SECRET=' + [Convert]::ToBase64String($jwtSecretBytes)
     $jwtConfig = $jwtConfig -replace '(?m)^TWIGGY_JWT_SECRET=[^\r\n]*', $jwtSecretLine
     [System.IO.File]::WriteAllText($jwtSecretPath, $jwtConfig, [System.Text.UTF8Encoding]::new($false))
     Remove-Variable jwtSecretBytes, jwtSecretLine
   }
   Remove-Variable jwtConfig, jwtEntries
   ```

3. Open the repository root in VS Code and choose **Run User Service** in **Run and Debug**. Flyway applies the User migrations and the service starts on port `8082`.

Send this local request from PowerShell to create a fresh evaluator user.

```powershell
Invoke-RestMethod -Method Post -Uri 'http://localhost:8082/api/eval/token' `
  -ContentType 'application/json' `
  -Body '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
```

Expect `{"token":"..."}`. An evaluator token is an HS256 JWT with issuer `twiggy-user` and audience `twiggy-mcp`. It expires after one hour.

#### Local signup and login

Choose an unused email and enter a password at the PowerShell prompt. Passwords require at least 8 characters and allow up to 72 UTF-8 bytes. Send the account and profile together to create a user.

```powershell
$userBaseUrl = 'http://localhost:8082'
$demoEmail = 'genie-demo@example.test'
$demoPassword = [System.Net.NetworkCredential]::new('', (Read-Host 'Choose a local password' -AsSecureString)).Password

$signupBody = @{
  email = $demoEmail
  password = $demoPassword
  profile = @{
    city = 'Bengaluru'
    addressText = 'Demo delivery address'
    lat = 13.04221
    lng = 77.61355
    diet = 'veg'
    allergens = @('peanut')
    budget = 500
  }
} | ConvertTo-Json -Depth 4

Invoke-RestMethod -Method Post -Uri "$userBaseUrl/api/auth/signup" `
  -ContentType 'application/json' -Body $signupBody
```

Signup returns `201 Created` with `{"userId":"..."}`. The profile's `addressText`, `lat`, and `lng` are optional. Supply the coordinates together when available.

In the same PowerShell session, sign in to get a bearer token.

```powershell
$loginBody = @{
  email = $demoEmail
  password = $demoPassword
} | ConvertTo-Json

$userLogin = Invoke-RestMethod -Method Post -Uri "$userBaseUrl/api/auth/login" `
  -ContentType 'application/json' -Body $loginBody
```

Login returns `200 OK` with `{"token":"..."}`. This HS256 JWT has issuer `twiggy-user` and audiences `twiggy-commerce` and `twiggy-mcp`. It expires after one hour.

#### Local profile reads, updates, and account deletion

Use the login bearer from `$userLogin` to read your profile. The endpoint derives the user ID from the token.

```powershell
$userAuthHeaders = @{ Authorization = "Bearer $($userLogin.token)" }
Invoke-RestMethod -Method Get -Uri "$userBaseUrl/api/profile" -Headers $userAuthHeaders
```

`GET /api/profile` returns the same profile body as PATCH with `200 OK` and `Cache-Control: no-store`. Missing or invalid login tokens, evaluator tokens, and tokens for deleted accounts receive `401`.

Send the profile fields you want to update in a flat JSON body.

```powershell
Invoke-RestMethod -Method Patch -Uri "$userBaseUrl/api/profile" `
  -Headers $userAuthHeaders -ContentType 'application/json' `
  -Body '{"diet":"jain","allergens":["peanut"],"budget":400}'
```

`PATCH /api/profile` returns `200 OK` with the current profile, `profileRevision`, and `updatedAt`. Send `"allergens":[]` to clear exclusions or `"addressText":null` to clear the street address. Supply `lat` and `lng` together as numbers, or set both to `null` to clear the coordinates. Changing the city or address without supplying new coordinates clears the old coordinates.

To delete a disposable local test account, send the following request separately with that account's login token.

```http
DELETE http://localhost:8082/api/account
Authorization: Bearer <disposable-account-login-token>
```

`DELETE /api/account` returns `204 No Content` after deleting that account, its credentials, profile, and saved allergen exclusions. Subsequent account requests with that account's token receive `401`.

#### Private MCP authentication and profile lookup

FastMCP delegates verification of login and evaluator bearer tokens to the User Service at `GET /internal/profiles/me`. Spring verifies the JWT and loads the profile for its `sub` in one call.

```http
GET http://localhost:8082/internal/profiles/me
Authorization: Bearer <mcp-user-jwt>
```

The private route returns the verified user's profile with `200` and `Cache-Control: no-store`. A missing or invalid bearer or a token for a deleted account returns `401`. Spring checks the HS256 signature, expiry, UUID subject, issuer `twiggy-user`, and audience `twiggy-mcp`.

Keep this verification route on the private service network. FastMCP will use the returned profile as its authenticated request context. Catalogue lookup for allergen codes and FastMCP wiring are planned.

#### Private API for preference memory

Send the signed-in user's Commerce login JWT as `Authorization: Bearer <login-jwt>`. The User Service takes the summary owner from the verified JWT subject. Keep these paths on the private service network.

| Method and path | Request and result |
| --- | --- |
| `GET /internal/profiles/me/chat-summaries` | Returns the actor's latest 20 summaries with their preference hints. |
| `PUT /internal/profiles/me/chat-summaries/{conversationId}` | Saves `summaryText`, `preferenceHints`, and a nonnegative `revision`. An identical retry returns the saved summary. A stale revision or different content at the same revision returns `409`. |
| `DELETE /internal/profiles/me/chat-summaries/{conversationId}` | Clears the actor's summary for that conversation and returns `204`. Account deletion also removes the user's saved summaries. |

Each preference hint has `kind`, `value`, and `source` fields. For example, `{"kind":"spice","value":"mild","source":"EXPLICIT"}` records a preference the user stated. Genie still needs to call these routes.

The optional group policy lookup is disabled until Ordering can verify which users belong to the group.

### Run Ordering Service

1. Create a separate PostgreSQL database named `twiggy_ordering`. If `orderingService/.env` is missing, copy [`orderingService/.env.example`](orderingService/.env.example). Fill in the three JDBC connection settings and use the same `TWIGGY_JWT_SECRET` as User Service. Ordering applies its own Flyway migration at startup.
2. For standalone development, run User and a seeded Catalogue, then select **Run Ordering Service** in VS Code. The direct endpoint is `http://localhost:8083`. For the integrated stack, use **Run Ordering Service (Cloud)** and send client requests to Gateway on `http://localhost:8080`.
3. Sign in to obtain a login bearer and save delivery coordinates on the User profile before checkout. A city-only eval bearer can call the private Ordering service for integration testing. Eval profiles use fixed coordinates based on the supplied restaurant locations in their city. Gateway's public Ordering routes require a login bearer.

| Method and path | Request or result |
| --- | --- |
| `GET /api/cart` | Current cart, its revision, and estimated total and ETA. |
| `PATCH /api/cart` | Set `budgetCap` in rupees, `maxEtaMinutes`, or `excludeAllergens`. Omitted fields keep their previous values. Use `null` to clear a cap and `[]` to clear added exclusions. |
| `POST /api/cart/items` | Add `{dishId, quantity}` with an optional `constraints` object. An add updates the item and constraints atomically. |
| `PATCH /api/cart/items/{dishId}` | Set a positive `{quantity}`. |
| `DELETE /api/cart/items/{dishId}` | Remove the dish and return the updated cart. If the remaining lines cannot be priced, the cart still shows their quantities with `pricingAvailable: false`. |
| `POST /api/cart/swap` | Replace `{dishId, replacementDishId}`, retaining the quantity. |
| `POST /api/cart/preview` | Return the cart, `confirmationId`, `expiresAt`, and `requiresReconfirmation`. |
| `POST /api/orders` | Submit `{confirmationId}` after approval. A successful response returns `201` and an `orderId`. |
| `GET /api/orders/{orderId}` | Track the caller's order. |
| `POST /api/orders/{orderId}/cancel` | Cancel before the order reaches `OUT_FOR_DELIVERY`. |

The cart contains dishes from one restaurant. Ordering rechecks availability, diet, allergens, the full-cart budget, and ETA against authoritative profile and Catalogue data. The total is the sum of line prices. ETA uses the longest preparation time and Catalogue's travel estimate. Confirmations expire after five minutes by default. A changed cart, profile, or quote requires a fresh preview. For totals above ₹2,000, the first placement attempt returns `409 RECONFIRM_REQUIRED` with a replacement ID. Submit that ID after the next explicit approval.

Tracking derives the order status from its saved placement time. The default demo transitions happen after 5, 15, 45, and 75 seconds. Configure the thresholds and confirmation lifetime in [`config-repo/ordering-service.yaml`](config-repo/ordering-service.yaml).

### Run the integrated Spring stack

1. Complete the Catalogue, User, and Ordering setup above. Copy [`gatewayServer/.env.example`](gatewayServer/.env.example) to `gatewayServer/.env`. Set the same `TWIGGY_JWT_SECRET` in User, Ordering, and Gateway so they can verify User-issued tokens. Each service reads its own `.env`.
2. In VS Code, open the repository root. Run **Java: Import Java Projects into Workspace** from the Command Palette and wait for all six Maven projects to appear.
3. Start the launch configurations in the order below. Stop any running standalone Commerce services first to free their ports. Wait for Eureka and Config Server to start before launching their clients.

| VS Code launch | Local URL | Role |
| --- | --- | --- |
| Run Eureka Server | `http://localhost:8761` | Private service registry and dashboard |
| Run Config Server | `http://localhost:8888` | Private configuration server loading `config-repo/` from the workspace root |
| Run User Service (Cloud) | `http://localhost:8082` | Loads `user-service` config and registers with Eureka |
| Run Catalogue (Cloud) | `http://localhost:8081` | Loads `catalogue-service` config and registers with Eureka |
| Run Ordering Service (Cloud) | `http://localhost:8083` | Loads `ordering-service` config, registers with Eureka, and resolves User and Catalogue through the registry |
| Run Gateway | `http://localhost:8080` | Loads `gateway-service` config and routes to registered instances |

User, Catalogue, and Ordering require Config Server when the `cloud` profile is active. Their standalone launches run without Config Server or Eureka. Deployment can set `TWIGGY_CONFIG_SERVER_URL` and `TWIGGY_EUREKA_URL` to private addresses. Set `TWIGGY_CONFIG_REPO_URI` to a `file:` URI with a trailing slash when Config Server runs outside the repository root. Set `SERVER_ADDRESS` and `TWIGGY_SERVICE_HOST` on cloud Commerce services for deployments that use private container addresses.

Open `http://localhost:8888/ordering-service/cloud` to inspect the non-secret Ordering settings, including confirmation expiry and simulator timings. Look for `USER-SERVICE`, `CATALOGUE-SERVICE`, and `ORDERING-SERVICE` at `http://localhost:8761`. Allow a registry refresh after the services register. Gateway routes are declared in [`config-repo/gateway-service.yaml`](config-repo/gateway-service.yaml).

Use `http://localhost:8080` for the signup, login, profile, evaluator, cart, and order examples. Signup, login, and `POST /api/eval/token` are public. Use a login bearer token for profile, account deletion, restaurant search, menus, `/api/cart`, and `/api/orders` through Gateway. The evaluator token is issued for MCP. Keep the other service ports private when deploying. MCP and chat routes depend on the upcoming Python service.

## Evaluator access and test logins

Once the gateway is deployed, set `TWIGGY_BASE_URL` to its URL and call `POST /api/eval/token` to create a fresh test user.

```bash
curl -X POST "$TWIGGY_BASE_URL/api/eval/token" \
  -H 'Content-Type: application/json' \
  -d '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
```

The endpoint must return `{"token":"..."}`. In MCP Inspector, select Streamable HTTP, connect to `$TWIGGY_BASE_URL/mcp`, and send the token in the `Authorization: Bearer <token>` header. The accepted diets are `veg`, `jain`, `eggetarian`, and `nonveg`. Each token request creates a fresh user for isolated testing.

**Web test login** remains pending for the deployed Genie app.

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
| M1 · Accounts, profiles, and user isolation | Local signup, login, profile reads and updates, account deletion, and evaluator tokens available. Private profile read ready for Python consumer wiring. |
| M2 · Search, menus, carts, and order simulator | Implemented in the Spring stack, including order tracking and cancellation. |
| M3 · Remote MCP tools and checkout confirmation | Planned |
| M4 · Genie chat, cart edits, and live cart | Planned |
| M5 · Diet, allergen, budget, and injection safeguards | Planned |
| M6 · End-to-end eval runner and results | Planned |
| Optional Razorpay Test Mode payment | Planned |
| Spring infrastructure | Local Config Server, Eureka, and JWT-validating Gateway for User, Catalogue, and Ordering routes |
| Architecture, low-level, and database designs | Available |
| Public deployment | Pending |

## Evals

The provided [`intents.json`](data/twiggy_genie_v1/intents.json) contains 40 sample requests with expected outcomes. The eval runner will exercise at least 25 end to end and report task success, constraint violations, average tool calls, latency, and cost. Measured results will be added here after the first run.

## AI usage log

| Activity | AI contribution |
| --- | --- |
| Dataset analysis | Codex checked catalogue counts, dish IDs, data quality, and sample intents against the supplied menus. |
| Technical planning | Codex helped outline the Spring Boot, Spring Cloud Gateway, FastMCP, React, and Neon architecture and map it to the judging contract. |
| Spring infrastructure | Codex wired Central Config, Eureka registration, and Gateway routing and bearer validation. |
| Ordering | Codex implemented cart validation, transactional checkout, confirmation stages, tracking, and cancellation. |
| Documentation | Codex drafted the problem statement, README, backend plan, and architecture, low-level, and database designs from the supplied brief and project decisions. |
