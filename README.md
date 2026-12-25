# Twiggy Genie

Twiggy Genie is a hackathon project for ordering food through an MCP-capable assistant or Twiggy’s own web chat. A request like “Find me something spicy and vegetarian under ₹300, with no peanuts, that arrives in 30 minutes” should produce a cart that respects those constraints and an order preview the user can approve.

**Project status:** The dataset, challenge brief, and initial Catalogue service are available. The end-to-end application, deployment URL, and eval results are pending.

## Architecture

| Component | Stack | Responsibility |
| --- | --- | --- |
| API gateway | Spring Cloud Gateway | Public entry point for authentication and routing |
| User service | Spring Boot, Flyway | Accounts, bearer tokens, delivery profiles, and eval users |
| Catalogue service | Spring Boot, Flyway | Dataset import, restaurant and menu search, allergen codes, and ETA estimates |
| Ordering service | Spring Boot, Flyway | Cart rules, checkout confirmations, order placement, and simulated tracking |
| Payment service | Spring Boot, mock provider and Razorpay Test Mode | Optional test payments for placed orders |
| MCP and chat backend | Python, FastMCP, FastAPI | Typed MCP tools over Streamable HTTP and Genie’s chat route, which calls those same tools |
| Genie web app | React | Streaming chat, readable tool calls, and a live cart |

Each Spring service owns its data in a dedicated Neon PostgreSQL database. Ordering binds an expiring confirmation ID to the user and cart revision. Genie asks for approval after showing the preview and asks again above ₹2,000.

See the [high-level design](ARCHITECTURE.md), [low-level design](LLD.md), [database design](database%20design.md), and [backend build plan](plan.md).

## Local setup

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

Invoke-RestMethod -Method Post -Uri "$userBaseUrl/api/auth/login" `
  -ContentType 'application/json' -Body $loginBody
```

Login returns `200 OK` with `{"token":"..."}`. This HS256 JWT has issuer `twiggy-user` and audiences `twiggy-commerce` and `twiggy-mcp`. It expires after one hour. Profile reads and updates, Gateway routing, and MCP authentication are planned.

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
| M1 · Accounts, profiles, and user isolation | Local signup, login, and evaluator tokens available. Profile reads and updates are planned. |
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
