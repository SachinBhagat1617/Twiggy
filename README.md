# Twiggy Genie

Twiggy Genie is a hackathon project for ordering food through an MCP-capable assistant or Twiggy’s own web chat. A request like “Find me something spicy and vegetarian under ₹300, with no peanuts, that arrives in 30 minutes” should produce a cart that respects those constraints and an order preview the user can approve.

**Project status:** The Spring Commerce stack, Python FastMCP server, and Gemini-powered Genie web app are live at [twiggy-black-psi.vercel.app](https://twiggy-black-psi.vercel.app). See the feature status and measured evaluation results below.

## Architecture

| Component | Stack | Responsibility |
| --- | --- | --- |
| API gateway | Spring Cloud Gateway | Public entry point for authentication and routing |
| Central config | Spring Cloud Config Server | Non-secret settings from [`config-repo/`](config-repo/) |
| Service discovery | Eureka | Locates registered Spring services for the gateway |
| User service | Spring Boot, Flyway | Accounts, bearer tokens, delivery profiles, and eval users |
| Catalogue service | Spring Boot, Flyway | Dataset import, restaurant and menu search, allergen codes, and ETA estimates |
| Ordering service | Spring Boot, Spring Data JPA, Flyway | Cart rules, checkout confirmations, order placement, and simulated tracking |
| MCP and chat backend | Python, FastMCP, FastAPI, LangChain, Gemini | Typed MCP tools over Streamable HTTP. Genie uses LangChain to call those tools and stream Gemini replies. |
| Genie web app | React, Vite | Streaming chat, readable tool calls, and a live cart |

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

3. Complete the [runtime credentials](#runtime-credentials) setup before launching Catalogue. Flyway creates the Catalogue tables, and Hibernate validates the schema.

### Catalogue import

1. Stop any existing Catalogue run. In VS Code **Run and Debug**, choose **Seed Catalogue**. This launch uses the repository root, loads the same `catalogueService/.env`, and passes `--spring.profiles.active=seed`.
2. Wait for `Imported 120 restaurants and 3000 dishes`. The supplied fixture also creates **7 allergen codes** and **3,133 dish-allergen links**. Rerunning **Seed Catalogue** with the same fixture keeps the row counts stable.

The importer reads `restaurants.json` and `dishes.json` from [`data/twiggy_genie_v1`](data/twiggy_genie_v1). Set `TWIGGY_DATA_DIR` in `catalogueService/.env` to use a same-format dataset in another directory. The importer preserves the supplied IDs, verifies each dish's restaurant, and inserts the exact allergen codes before their links in the same transaction. Use a separate Neon development database or branch to try an unrelated catalogue. [Dataset field guide](data/twiggy_genie_v1/README.md)

### Read a menu

After seeding, stop **Seed Catalogue** and start the [integrated Spring stack](#run-the-integrated-spring-stack). Send a login bearer with `GET http://localhost:8080/api/restaurants/R001/menu`. The supplied fixture returns 25 dishes with their IDs, prices in rupees, preparation times, and allergen codes. An unknown restaurant ID returns `404` with `RESTAURANT_NOT_FOUND`.

### Search the catalogue

With the integrated stack running after seeding, try this request. With the supplied fixture, expect restaurant `R001` with dish `D0021` and an estimated ETA of 10 minutes.

```http
GET http://localhost:8080/api/restaurants?city=Bengaluru&cuisine=South%20Indian&maxPrice=300&diet=jain&excludeAllergens=peanut&lat=13.04221&lng=77.61355&maxEtaMinutes=10
Authorization: Bearer <login-jwt>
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

3. Start **Run User Service (Cloud)** as part of the [integrated Spring stack](#run-the-integrated-spring-stack). Flyway applies the User migrations. Client requests use Gateway on port `8080`.

Send this local request from PowerShell to create a fresh evaluator user.

```powershell
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/eval/token' `
  -ContentType 'application/json' `
  -Body '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
```

Expect `{"token":"..."}`. An evaluator token is an HS256 JWT with issuer `twiggy-user` and audience `twiggy-mcp`. It expires after one hour.

#### Local signup and login

Choose an unused email and enter a password at the PowerShell prompt. Passwords require at least 8 characters and allow up to 72 UTF-8 bytes. Send the account and profile together to create a user.

```powershell
$userBaseUrl = 'http://localhost:8080'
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

`GET /api/profile` returns a profile with `200 OK` and `Cache-Control: no-store`. A valid evaluator token can read its own profile for MCP. Gateway accepts a Commerce login bearer or a personal MCP token for registered profile changes. Account deletion requires the Commerce login bearer. Missing, invalid, or deleted-account tokens receive `401`.

Send the profile fields you want to update in a flat JSON body.

```powershell
Invoke-RestMethod -Method Patch -Uri "$userBaseUrl/api/profile" `
  -Headers $userAuthHeaders -ContentType 'application/json' `
  -Body '{"diet":"jain","allergens":["peanut"],"budget":400}'
```

`PATCH /api/profile` returns `200 OK` with the current profile, `profileRevision`, and `updatedAt`. Send `"allergens":[]` to clear exclusions or `"addressText":null` to clear the street address. Supply `lat` and `lng` together as numbers, or set both to `null` to clear the coordinates. Changing the city or address without supplying new coordinates clears the old coordinates.

To delete a disposable local test account, send the following request separately with that account's login token.

```http
DELETE http://localhost:8080/api/account
Authorization: Bearer <disposable-account-login-token>
```

`DELETE /api/account` returns `204 No Content` after deleting that account, its credentials, profile, saved allergen exclusions, personal MCP token, and chat summaries in User Service. Subsequent account requests with that account's token receive `401`.

#### Private MCP authentication and profile lookup

Ordering loads the current profile from User Service at `GET /internal/profiles/me`. User Service requires the private upstream credential, verifies the JWT or personal MCP token, and loads the profile for the authenticated account. FastMCP reads `GET /api/profile` through Gateway with the caller's bearer token.

```http
GET http://localhost:8082/internal/profiles/me
Authorization: Bearer <mcp-user-jwt>
X-Twiggy-Ordering-Key: <private-upstream-key>
```

The private route returns the verified user's profile with `200` and `Cache-Control: no-store`. A missing or invalid bearer or a token for a deleted account returns `401`. For a JWT, Spring checks the HS256 signature, expiry, UUID subject, issuer `twiggy-user`, and audience `twiggy-mcp`.

Keep the private profile route on the service network. For an evaluator profile without saved coordinates, User returns a city-based delivery estimate for the six dataset cities. Saved coordinates take precedence.

#### Preference memory

Genie remembers explicit food preferences such as “Remember I prefer mild dosa” in a summary scoped to the signed-in user and conversation. Genie saves short structured hints from the newest message and uses recent summaries and delivered personal orders as context in new chats. The saved diet, allergies, and cart constraints still govern search and checkout. User Service stores summaries and hints in PostgreSQL without storing chat transcripts.

| Gateway method and path | Request and result |
| --- | --- |
| `GET /api/chat-summaries` | Returns the caller's latest 20 summaries with their preference hints. |
| `PUT /api/chat-summaries/{conversationId}` | Saves `summaryText`, `preferenceHints`, and a nonnegative `revision`. An identical retry returns the saved summary. A stale revision or different content at the same revision returns `409`. |
| `DELETE /api/chat-summaries/{conversationId}` | Deletes the caller's summary for that conversation. Account deletion also removes the user's saved summaries. |
| `GET /api/orders/recent` | Returns up to five delivered personal orders for the caller, with restaurant and dish facts used for suggestions. |

Genie uses the signed-in user's Commerce login bearer through Gateway. Open **Preferences** to review or forget saved summaries. Use **New chat** to clear the current conversation while keeping saved preferences. Removing a chat summary leaves past orders available for suggestions.

Ordering verifies group membership before requesting current diet and allergen policies from User Service. The private lookup requires the Ordering service key and the signed-in user's bearer token.

### Run Ordering Service

1. Create a separate PostgreSQL database named `twiggy_ordering`. If `orderingService/.env` is missing, copy [`orderingService/.env.example`](orderingService/.env.example). Fill in the PostgreSQL connection settings. Flyway applies the Ordering migration at startup, and Hibernate validates the JPA mappings against it.
2. Start the integrated stack below and send all cart and order requests to Gateway at `http://localhost:8080`. Ordering's `8083` port is for authenticated Gateway traffic. A direct call with only a user JWT receives `403`.
3. Sign in to obtain a login bearer and save delivery coordinates on the User profile before checkout. Clients send the same `Authorization: Bearer <login-token>` header used by the other Commerce APIs.

| Method and path | Request or result |
| --- | --- |
| `GET /api/cart` | Current cart, its revision, and estimated total and ETA. |
| `PATCH /api/cart` | Set `budgetCap` in rupees, `maxEtaMinutes`, or `excludeAllergens`. Omitted fields keep their previous values. Use `null` to clear a cap and `[]` to clear added exclusions. |
| `POST /api/cart/items` | Add `{dishId, quantity}` with optional `constraints` and `allowOverBudget`. The latter prepares a draft above the saved profile budget. |
| `POST /api/cart/items?batch=true` | Add a dish selection or replace the cart in one update. Provide `expectedCartId`, `expectedRevision`, `restaurantId`, `dishIds`, `replace`, and optional `constraints`. |
| `PATCH /api/cart/items/{dishId}` | Set a positive `{quantity}`. |
| `DELETE /api/cart/items/{dishId}` | Remove the dish and return the updated cart. If the remaining lines cannot be priced, the cart still shows their quantities with `pricingAvailable: false`. |
| `POST /api/cart/swap` | Replace `{dishId, replacementDishId}`, retaining the quantity. |
| `POST /api/cart/preview` | Return the cart, `confirmationId`, `expiresAt`, `requiresReconfirmation`, `budget`, and `overBudget`. Use `{ "allowOverBudget": true }` to preview a saved-budget exception. |
| `POST /api/orders` | Submit `{confirmationId}` after approval. A successful response returns `201` and an `orderId`. |
| `GET /api/orders/{orderId}` | Track the caller's order. |
| `POST /api/orders/{orderId}/cancel` | Cancel before the order reaches `OUT_FOR_DELIVERY`. |

The cart contains dishes from one restaurant. Ordering rechecks availability, diet, allergens, the full-cart budget, and ETA against authoritative profile and Catalogue data. The total is the sum of line prices. ETA uses the longest preparation time and Catalogue's travel estimate. Confirmations expire after five minutes by default. A changed cart, profile, or quote requires a fresh preview. For totals above ₹2,000, the first placement attempt returns `409 RECONFIRM_REQUIRED` with a replacement ID. Submit that ID after the next explicit approval.

Genie first looks for the requested order within your saved budget. If a matching order needs a higher spend, the personal checkout preview shows your saved budget and the quoted total before you decide whether to proceed. Approval applies to that quote. Any explicit price cap, diet, allergen, or ETA restriction still applies.

Tracking switches to `OUT_FOR_DELIVERY` when the saved preparation time elapses and to `DELIVERED` when the checkout ETA elapses. For older orders without a saved preparation time, tracking estimates dispatch at 60% of the saved ETA. You can configure the acceptance and preparation delays in [`config-repo/ordering-service.yaml`](config-repo/ordering-service.yaml).

`delivery.etaMinutes` is the original estimate. `delivery.remainingEtaMinutes` rounds the time left up to whole minutes, and `delivery.estimatedDeliveryAt` gives the expected arrival timestamp. A delivered order has zero minutes left. A cancelled order has no remaining ETA or arrival timestamp.

### Try a group order

1. Run the integrated stack, open Genie at `http://127.0.0.1:8000/`, and select **Group order**. Sign in with a Twiggy account whose profile has delivery coordinates.
2. Create a group for an open restaurant in your city and copy the invite link. The group uses the host’s delivery point and address saved at creation. The link expires after 24 hours. The host can revoke it earlier.
3. Open the invite in another browser profile or an incognito window, sign in with a second account, and join. Members can send shared messages and type `@` to choose a name. Try “What should we have today?” for group suggestions, “@Genie, suggest a dish for @Priya” for an individual suggestion, or “For me one Chole Bhature” to choose a dish.
4. Genie shows the price, diet type, and listed allergens. A broad request can offer up to three eligible dishes, each with its own add button for the addressed member. A named dish has a single **Yes, add to my items** confirmation. Ordering checks each member's diet and allergens on their own items and applies the host's allergen exclusions across the cart. A vegetarian host and a non-vegetarian guest can choose dishes that fit their respective diets in the same order.
5. As the host, select **Preview group order**. The review in chat shows the dishes, total, ETA, and delivery destination. Choose **Yes, place order** to approve it or **No, keep cart** to continue editing. If a group member changes the cart after preview, review a fresh preview. Orders above ₹2,000 require a second explicit approval.

Ordering fixes the shared budget cap at creation and checks the host's current budget again at checkout. The group endpoints and responses are described in the [group ordering design](LLD.md#group-orders).

### Run the integrated Spring stack

1. Complete the Catalogue, User, and Ordering database setup above and configure the [runtime credentials](#runtime-credentials).
2. In VS Code, open the repository root. Run **Java: Import Java Projects into Workspace** from the Command Palette and wait for all six Maven projects to appear.
3. Start the launch configurations in the order below. Stop **Seed Catalogue** first if it is running. Wait for Eureka and Config Server to start before launching their clients.

| VS Code launch | Local URL | Role |
| --- | --- | --- |
| Run Eureka Server | `http://localhost:8761` | Private service registry and dashboard |
| Run Config Server | `http://localhost:8888` | Private configuration server loading `config-repo/` from the workspace root |
| Run User Service (Cloud) | `http://localhost:8082` | Private User API and profile lookup |
| Run Catalogue (Cloud) | `http://localhost:8081` | Private Catalogue API and quote lookup |
| Run Ordering Service (Cloud) | `http://localhost:8083` | Private Gateway destination. Registers with Eureka and uses it to resolve User and Catalogue |
| Run Gateway | `http://localhost:8080` | Loads `gateway-service` config and routes to registered instances |

User, Catalogue, and Ordering require Config Server when the `cloud` profile is active. Deployment can set `TWIGGY_CONFIG_SERVER_URL` and `TWIGGY_EUREKA_URL` to private addresses. Set `TWIGGY_CONFIG_REPO_URI` to a `file:` URI with a trailing slash when Config Server runs outside the repository root. Set `SERVER_ADDRESS` and `TWIGGY_SERVICE_HOST` on cloud Commerce services for deployments that use private container addresses.

Open `http://localhost:8888/ordering-service/cloud` to inspect the non-secret Ordering settings, including confirmation expiry and simulator timings. Look for `USER-SERVICE`, `CATALOGUE-SERVICE`, and `ORDERING-SERVICE` at `http://localhost:8761`. Allow a registry refresh after the services register. Gateway routes are declared in [`config-repo/gateway-service.yaml`](config-repo/gateway-service.yaml).

Use `http://localhost:8080` for Commerce examples. Signup, login, and `POST /api/eval/token` are public. Use a login bearer for the browser and account changes. Gateway also accepts evaluator bearers on profile reads, catalogue, personal cart, and personal order routes used by MCP. Keep the other Spring ports private when deploying. The [Python service](#run-fastmcp-and-genie) listens on port `8000` locally.

### Build and run with Docker Compose

Use Java 21, Maven, and a Linux Docker engine. Select **Moby (dockerd)** in Rancher Desktop or **Linux containers** in Docker Desktop. Fill in the existing per-service `.env` files, including `mcp_server/.env`. Set the Python JWT secret to the same value used by Spring and set its Gemini key for chat. [Runtime credentials](#runtime-credentials)

From the repository root, build the six Spring images and the `genie` image. The Genie image runs FastAPI, FastMCP, and the LangChain agent. Its Docker build compiles the React app and includes the resulting static files. [Build script](deploy/docker/build-images.ps1) · [Genie Dockerfile](mcp_server/Dockerfile)

```powershell
.\deploy\docker\build-images.ps1
```

Pass a Compose service name to build only that image.

```powershell
.\deploy\docker\build-images.ps1 -Service ordering-service
docker compose build genie
```

If the Catalogue database is empty, import the bundled dataset once. The command exits after the import.

```powershell
docker compose run --rm --no-deps -e SPRING_PROFILES_ACTIVE=seed -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service
```

To load the demo venues, import the separate catalogue directory. It adds **Spice House 7** and two dishes in Bengaluru, plus **Pune Biryani Kitchen** and a ₹250 Paneer Biryani in Pune. The organiser’s original files stay available for the unmodified evaluation.

```powershell
$demoDir = (Resolve-Path .\data\twiggy_demo_fixture).Path
docker compose run --rm --no-deps -v "${demoDir}:/twiggy-demo:ro" -e TWIGGY_DATA_DIR=/twiggy-demo -e SPRING_PROFILES_ACTIVE=seed -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service
```

Start the stack and check its containers. Allow time for the services to register with Eureka before calling the API.

```powershell
docker compose up -d
docker compose ps
```

Open Genie at `http://127.0.0.1:8000/` and connect external MCP clients to `http://127.0.0.1:8000/mcp`. Compose connects Genie to `http://gateway-server:8080` on the private network and supplies credentials at runtime through the local `.env` files. It publishes Gateway on host port `8080`. Set `TWIGGY_GENIE_PORT=8010` in the Compose environment if you want to run the container alongside a local Python process on port `8000`. Set `TWIGGY_GATEWAY_PORT` if the host already uses port `8080`. Stop the stack with `docker compose down`. [Compose configuration](compose.yaml)

#### View and rotate local logs

From the repository root, follow all container logs in one stream. Compose prefixes each line with its service name.

```powershell
docker compose logs --follow --timestamps --tail 100
```

Docker rotates each container's log at about 5 MB and keeps one segment. It drops the previous segment on rotation. The setting takes effect on container creation, so run `docker compose up -d` when you are ready to recreate an existing stack with the new configuration. Java services launched directly from VS Code log to their Run and Debug consoles. [Docker log rotation](https://docs.docker.com/engine/logging/drivers/local/)

The build and Compose use the same image names. `TWIGGY_IMAGE_PREFIX` defaults to `twiggy` and `TWIGGY_IMAGE_TAG` to `1.0`. If you build the seven images on one PC and run them on another, save them in one archive.

```powershell
$images = docker compose config --images
docker image save -o twiggy-images.tar @images
```

On your personal PC, load the archive. To publish an image to Docker Hub, sign in on that PC and tag it with your own namespace. Repeat the tag and push commands for each image you want to publish.

```powershell
docker image load -i twiggy-images.tar
docker login
docker image tag twiggy-gateway-server:1.0 your-dockerhub-username/twiggy-gateway-server:1.0
docker image push your-dockerhub-username/twiggy-gateway-server:1.0
```

Use your approved transfer method for the source and image archive. Keep populated `.env` files out of the archive and configure the credentials on the destination machine.

### Deployment references

| Hosted check | Status |
| --- | --- |
| Live URL | [https://twiggy-black-psi.vercel.app](https://twiggy-black-psi.vercel.app) |
| Incognito verification | Pending |

For a Vercel deployment, start at [step 3 of the Vercel guide](deploy/vercel/GITHUB-DEPLOYMENT.md#3-prepare-the-hosted-neon-databases). Vercel builds the five hosted services from the GitHub source using [`vercel.json`](vercel.json). Supply the values in the [Vercel environment template](deploy/vercel/.env.example). The guide's earlier Docker Hub steps are optional for running images on a [Compose host](deploy/DEPLOYMENT.md). The latest organiser evaluation used the local Docker stack.

### Test the backend in Postman

Open **Twiggy → Twiggy API tests** in Postman. On another PC, import the [portable collection](deploy/postman/Twiggy.postman_collection.json). The public requests use Gateway at `http://localhost:8080` by default. Set `twiggyBaseUrl` locally to use a deployed Gateway.

1. In the Twiggy collection's **Variables** tab, add a local `twiggyPassword` for the disposable host account. For group orders, also add `twiggyGuestPassword` for the guest. The examples use `twiggy-host@example.test` and `twiggy-guest@example.test`. Override `twiggyEmail` or `twiggyGuestEmail` locally to use different test accounts.
2. Send **Sign up test account**, **Login and save bearer**, and **Read restaurant menu** individually. Login saves the Commerce bearer locally. Cart and group preview requests save their own confirmation IDs. The evaluator request saves a separate bearer for MCP.
3. To try checkout, add one dish, preview the cart, and send **Place confirmed cart order** after approving the preview. For a group order, have the guest join the host's invite and add an item before the host previews. The collection includes manual delete, cancel, and revoke requests for disposable test data.

**Internal diagnostics** are for direct local access to the private User and Catalogue ports. They require a local `twiggyOrderingKey` equal to the configured `TWIGGY_ORDERING_UPSTREAM_KEY`. With the default Compose networking, use the Gateway folders for normal manual testing.

### Runtime credentials

Copy any missing `.env` files from the [Catalogue](catalogueService/.env.example), [User](userService/.env.example), [Ordering](orderingService/.env.example), [Gateway](gatewayServer/.env.example), and [Genie](mcp_server/.env.example) templates. Keep `TWIGGY_JWT_SECRET` identical in User, Gateway, and Genie. Generate a separate random 32-byte value for each of the four keys below and encode each in standard Base64. Use the same value wherever that variable is listed.

| Variable | `.env` files that use it |
| --- | --- |
| `TWIGGY_USER_GATEWAY_KEY` | Gateway, User |
| `TWIGGY_CATALOGUE_GATEWAY_KEY` | Gateway, Catalogue |
| `TWIGGY_ORDERING_GATEWAY_KEY` | Gateway, Ordering |
| `TWIGGY_ORDERING_UPSTREAM_KEY` | Ordering, User, Catalogue |

Gateway supplies the appropriate service key on each request and adds the verified user ID when the service needs it. Ordering uses the upstream key for its private User and Catalogue calls. A direct client request to a Commerce service returns `403`, even with a valid user JWT. Store these keys in local `.env` files or deployment secrets.

## Run FastMCP and Genie

The Compose stack also starts FastMCP and Genie. The commands below start Python and build React directly on your development machine. [Build and run with Docker Compose](#build-and-run-with-docker-compose)

Start the [Spring stack](#run-the-integrated-spring-stack) and seed the Catalogue first. If you run Spring in Docker, rebuild `user-service`, `ordering-service`, and `gateway-server` from the current source so the images include the MCP bearer routes and personal token migration.

Open PowerShell at the repo root and run these commands. Use Python 3.11 or newer. The dependencies and protocol tests were checked with Python 3.13.

```powershell
Set-Location .\mcp_server
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

In `mcp_server/.env`, set `TWIGGY_JWT_SECRET` to the same Base64 value used by Spring User and Gateway. For chat, create a Gemini API key in Google AI Studio and set `GEMINI_API_KEY`. The default model is `gemini-3.1-flash-lite`. Set `GEMINI_MODEL` to a model ID available to your account if needed. Keep actual values in `.env` locally or in deployment environment variables. The Gemini key is needed for chat. Evaluators call the MCP tools directly using their Twiggy token. [Gemini API keys](https://ai.google.dev/gemini-api/docs/api-key)

The React source is in `Frontend/` at the repository root. Use Node.js 20.19+ on the 20.x line or Node.js 22.12+ to build it. Continue in `mcp_server/` for these commands. FastAPI serves the built files from `Frontend/dist`. [Vite production builds](https://vite.dev/guide/build)

```powershell
npm.cmd --prefix ..\Frontend ci
npm.cmd --prefix ..\Frontend run build
.\.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000
```

Open `http://127.0.0.1:8000/`, create a disposable Twiggy account, and sign in. Signup loads available cities and allergen codes from the seeded Catalogue. Give a delivery location in the profile if testing ETA or checkout. Try a request for a vegetarian dish, then “make it two” or “swap it for something less spicy.” Genie shows each active tool and streams validated reply sentences as they arrive. Expand **Tool activity** for the full trace. Checkout requires an approved preview. For totals above ₹2,000 Genie asks a second time.

Open **Preferences** to edit your display name, delivery location, diet, allergens, and default budget. Genie answers “What is my name?” from the saved display name. A written address is enough to browse. For ETA filters and checkout, paste your map pin’s coordinates as `latitude, longitude` into chat, review the point on the map, then select **Save profile change**. Chat also accepts Google Maps links with a coordinate `q` or `query` and OpenStreetMap links with `mlat` and `mlon`. For shorter share links, copy the pin’s coordinates from Maps. If you’re already at the delivery address, **Use current location** is available in Preferences. Changing the written address clears the old delivery point until you choose one again. The evaluator token continues to use its test location for the supplied city.

In chat, try “Change the preference to nonveg,” “Add peanut to my allergens,” “Set my budget to ₹600,” “Change my delivery city to Pune,” or “Set my delivery address to AECS Layout.” You can also set your display name or save a food preference with “I usually order idli.” Select **Save profile change** to approve the displayed update.

Ask “What is my preference?” to check your saved diet, allergens, and budget. You can request several changes together, for example “Change it to non veg and in allergy add peanut and budget decrease to 2k.” Review the combined change and select **Save profile change** once. Reply “yes” to Genie’s offer to see food options. Broad suggestions for a non-vegetarian profile include both vegetarian and non-vegetarian dishes when both fit the saved allergens and budget. Asking for vegetarian options returns vegetarian dishes.

The maximum delivery time applies to your current cart and can carry over from a constrained search or dish selection. Ask “What is my ETA limit?”, “Set my ETA limit to 60 minutes”, or “Clear my ETA limit”. The same controls are available in **Your cart** and **Preferences**. Chat recommendations use the active limit and your delivery pin to check eligible ETAs.

Ask “Give me 10 dishes to order” to see 10 selectable dishes when enough matches are available. Genie reports how many fit your request and shows up to 12 per reply. To add several dishes in chat, select cards from one restaurant and choose **Add to cart**. Genie checks the menu and updates the cart directly with the selected items. When the selection is from a different restaurant, Genie offers **Replace cart** or **Keep current cart**. The approved batch replaces the cart only if the selection is valid and the cart revision matches the preview. Checkout requires its own preview and confirmation.

Open **Explore** to browse your city's restaurants and menus using cuisine, spice, price, and ETA filters. Choose a dish to start a chat draft. In **Your cart**, use the quantity controls or remove individual items. **Clear cart** asks for approval before removing all items. **Preview order** opens the checkout review in chat. After placement, track the order in chat or open **Orders** to review your personal and hosted group orders. Active order updates arrive over SSE while the tracking view is open.

For a local walkthrough, set `TWIGGY_DEMO_DELIVERY_ENABLED=true` in `orderingService/.env` and recreate the Ordering container with `docker compose up -d ordering-service`. Signed-in owners can then select **Demo: advance to [next stage]** on an active order in Genie or **Orders**. Each click advances one stage and updates live tracking. The demo control is off by default.

For React development, keep Python running on port `8000`. Open another terminal at the repository root and run `npm.cmd --prefix .\Frontend run dev`. Open `http://127.0.0.1:5173/genie/`. Vite proxies Genie API requests to FastAPI as you edit the frontend. For MCP-only testing, you can start Python without building the web interface.

For a repeatable protocol and approval check, run `.\.venv\Scripts\python.exe -m unittest discover -s tests -v` from `mcp_server`. The tests use a simulated Commerce backend and model while exercising real Streamable HTTP and the LangChain MCP adapter.

### Genie request guardrails

In a signed-in chat, a greeting such as “Hi” gets a standard reply. Explicit requests for code, unrelated calculations, internal prompts, or instruction overrides get a short redirect to food ordering. These replies skip Gemini and Commerce and are omitted from later model context. A greeting followed by an order request still goes through normal chat.

### Gemini availability

Genie can retry an interrupted Gemini call once before it shows model text or starts an order-related write. For a Gemini rate-limit response, it retries only when the provider supplies a short retry delay. Cart and order writes run outside the Gemini retry loop. Account, cart, and order controls that use Commerce directly continue to work while Gemini is unavailable.

Each Genie process limits Gemini to three concurrent calls and 60 attempts per minute by default. A call waits up to five seconds for capacity. After four consecutive temporary provider failures, the circuit pauses Gemini calls for 30 seconds and then allows one test call. Adjust the optional `GEMINI_*` settings in [`mcp_server/.env.example`](mcp_server/.env.example) to match your provider quota. For several replicas sharing one API key, account for the combined traffic when setting these limits. [Gemini troubleshooting](https://ai.google.dev/gemini-api/docs/troubleshooting)

Twiggy MCP accepts typed food-ordering calls. Its catalogue text fields reject clear programming or instruction override requests before the catalogue lookup. Codex and Claude manage their own conversations outside calls to Twiggy. Checkout and account permissions are enforced by the service handling each operation.

## Voice ordering and Hinglish

1. Open Genie in Chrome on localhost or the deployed HTTPS site. The **Mic** button is in the chat composer. Sign in to use it and choose **Hinglish** or **English (India)** under **Chat language**. In **Auto**, typing follows the language of your message and the microphone starts in Hinglish.
2. Select **Mic**, allow microphone access, and speak. Try “Mujhe ₹300 ke andar spicy veg dosa chahiye, bina moongfali ke.” Finish speaking or select **Stop mic**. Review and edit the transcript before you select **Send**.
3. Select **Read aloud** on a completed reply to hear it, or **Stop reading** to end playback. Review the cart preview and select **Confirm order** when ready. You can also send an exact `haan` or `हाँ` after the preview. Orders over ₹2,000 still require a second approval.

The browser handles recognition and playback. Twiggy sends the edited transcript to its existing text chat endpoint and reads the returned text aloud with an available browser voice. Voice adds no separate speech API key or paid service. Normal chat still uses the configured Gemini text quota. Microphone support and Hinglish recognition vary by browser and device. You can type if speech recognition is unavailable or the transcript needs a correction. [Speech recognition](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition) · [Available voices](https://developer.mozilla.org/en-US/docs/Web/API/SpeechSynthesis/getVoices)

## Weather-aware welcome suggestions

Sign in and open a new Genie chat. The chat header shows the current temperature and conditions for your delivery location and refreshes every five minutes. The welcome panel shows up to three eligible dishes, with prices, available ETAs, and a reason for each pick. Genie ranks dishes using saved preferences, delivered orders, local weather, and meal time. Choose a dish to draft a chat message, or type your own request. The header and welcome panel work without a Gemini key.

In chat, try “What should I have today?” or “What should I eat in this weather?” Genie can call the read-only `get_local_weather` MCP tool to guide a catalogue search. Specific food requests such as “I want to have some breakfast” go straight to food options. Chat recommendations appear as cards with catalogue prices and available ETAs. **Choose dish** drafts a chat request for the selected dish. The initial suggestions and chat both apply the user's saved diet, allergens, and budget.

The non-commercial demo uses Open-Meteo's current conditions without an API key. Genie sends rounded coordinates, or the approximate city centre for a supported city when delivery coordinates are missing. Successful lookups are cached for five minutes. If weather is unavailable, the welcome panel still ranks eligible dishes using preferences, order history, and meal time. Weather data by Open-Meteo under CC BY 4.0. [Open-Meteo forecast API](https://open-meteo.com/en/docs#current_weather) · [Usage terms](https://open-meteo.com/en/terms)

## Connect your Twiggy account to an assistant

Open **Connect to MCP** in the top navigation or go to `http://127.0.0.1:8000/genie/connect`. Sign in and choose **1, 7, 30, or 90 days**, or select a custom future expiry within 90 days. Generate the token and copy it along with the MCP URL. Twiggy shows the full token once. You can revoke it or generate a replacement from that page. A replacement immediately invalidates the old token for new requests.

- **Codex** supports Streamable HTTP with a bearer token from an environment variable. Add the following to your Codex `config.toml`, substitute your actual MCP URL, and set `TWIGGY_MCP_TOKEN` in the environment that launches Codex. Reload Codex after making the change. [Codex MCP setup](https://learn.chatgpt.com/docs/extend/mcp?surface=cli)

  ```toml
  [mcp_servers.twiggy]
  url = "https://your-twiggy-host.example/mcp"
  bearer_token_env_var = "TWIGGY_MCP_TOKEN"
  ```

- **Claude Desktop** supports a remote custom connector. Add Twiggy's public HTTPS MCP URL, then enter the token in the **API key** bearer option or the **Request headers** section, depending on the connector screen. [Claude custom connectors](https://support.claude.com/en/articles/11175166-get-started-with-custom-connectors-using-remote-mcp), [Claude request headers](https://support.claude.com/en/articles/11176164-use-connectors-to-extend-claude-s-capabilities)
- **MCP Inspector** also accepts a personal token. Choose **Streamable HTTP** and use `Authorization: Bearer <token>`. On the machine running FastMCP, local clients can use `http://127.0.0.1:8000/mcp`.

The personal token identifies your Twiggy account on MCP and its personal ordering routes. It expires at the time shown in Genie. To prevent an old token from being reused, replace it or revoke it under **Connect to MCP**. For direct API testing through Gateway, use your normal login bearer with `GET`, `POST`, or `DELETE /api/mcp-token`. `POST` accepts `{"durationDays":7}` or `{"expiresAt":"<ISO 8601 timestamp>"}` and is the only management response that includes the full token.

With a personal token, call `preview_profile_update` with `{"changes":{"diet":"nonveg"}}` to review the proposed change. The assistant should show the returned confirmation summary and wait for your approval. It can then call `apply_profile_update` with the returned confirmation ID and proof and `confirmed: true`. A preview expires after five minutes. The `changes` object also accepts `budget`, `allergens`, `add_allergens`, `remove_allergens`, `display_name`, `city`, `address_text`, `lat` and `lng` together, or a separate `food_preference` with a `kind` of `like`, `dislike`, or `usual` and a food `value`.

## Evaluator access and test logins

Locally, use `http://127.0.0.1:8000` as `TWIGGY_BASE_URL`. The Python app forwards `POST /api/eval/token` to Spring. On Vercel, use the public project origin. `/api/eval/token` routes directly to Gateway and `/mcp` routes to Genie.

```powershell
$twiggyBaseUrl = 'http://127.0.0.1:8000'
$twiggyEvalProfile = @{ diet = 'veg'; allergens = @('peanut'); city = 'Bengaluru'; budget = 500 }
$twiggyEvalTokenResponse = Invoke-RestMethod -Method Post -Uri "$twiggyBaseUrl/api/eval/token" `
    -ContentType 'application/json' -Body ($twiggyEvalProfile | ConvertTo-Json)
```

The endpoint returns `{"token":"..."}`. Start MCP Inspector with `npx.cmd --yes @modelcontextprotocol/inspector`. Select **Streamable HTTP**, enter `http://127.0.0.1:8000/mcp` locally, and use `$twiggyEvalTokenResponse.token` as the bearer value. Click **Connect**, then **List Tools**. The accepted diets are `veg`, `jain`, `eggetarian`, and `nonveg`. Each token request creates a fresh user for isolated testing.

Start with `search_restaurants` using `max_price: 300` and `max_eta_minutes: 30`. Pass an eligible result's `dishId` as `dish_id` to `add_to_cart`. Use `view_cart` and `preview_order`, then pass the preview's `confirmationId` as `confirmation_id` to `place_order` after approving the preview. `track_order` and `cancel_order` take the placed order's ID as `order_id`.

### Web test logins

Open Genie and use **Sign up** to create a disposable test account. Choose a password at signup and use it to sign in. For group testing, open the guest account in a separate browser profile or incognito window.

| Test account | Example email | Example profile |
| --- | --- | --- |
| Reviewer or group host | `twiggy-host@example.test` | Bengaluru, vegetarian, peanut exclusion, ₹900 budget |
| Group guest | `twiggy-guest@example.test` | Bengaluru, non-vegetarian, ₹500 budget |

Set a delivery pin for ETA and checkout tests. Use a new test email if the example is already registered. The evaluator bearer above is for MCP tool testing. Web sign-in uses the email and password you chose at signup.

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
| M1 · Accounts, profiles, and user isolation | Local signup, login, profile reads and updates, account deletion, and evaluator tokens available. |
| M2 · Search, menus, carts, and order simulator | Implemented in the Spring stack, including order tracking and cancellation. |
| M3 · Remote MCP tools and checkout confirmation | All eight required typed tools at `/mcp` with per-user bearer authentication and Spring confirmations. Registered users can create and revoke a personal MCP token in Genie. |
| M4 · Genie chat, cart edits, and live cart | Python chat and browser UI implement streamed Gemini replies via LangChain, tool traces, live cart, and explicit approval. Requires a Gemini key. |
| M5 · Diet, allergen, budget, and injection safeguards | Commerce validates cart and checkout constraints. MCP omits dataset descriptions and checks free-text search inputs. Genie gates placement and saved-budget exceptions with explicit approval. See the live eval results below. |
| M6 · End-to-end eval runner and results | Live MCP smoke and acceptance checks, plus evaluation of the 40 organiser intents, are available below. |
| G1 · Streaming replies and tool trace | Live SSE streams active tool status, verified cards, and validated reply sentences. Checkout wording and amounts are checked before display. |
| Bonus · Group orders | Shared links, WebSocket chat, member mentions, Genie food suggestions, and host checkout. |
| G2 · Preference memory | Genie uses account-scoped summaries and recent delivered orders. Users can review and delete summaries in the web app. |
| G3 · Live order tracking | Active orders show status updates over SSE in chat and on the Orders page. |
| Bonus · Weather and meal-time suggestions | Signed-in Genie welcome recommendations and `get_local_weather` on MCP. |
| Bonus · Voice ordering and Hinglish | Browser microphone dictation into an editable draft, per-reply playback, and Hinglish or Indian English chat replies. |
| Spring infrastructure | Local Config Server, Eureka, and JWT-validating Gateway for User, Catalogue, and Ordering routes |
| Architecture, low-level, and database designs | Available |
| Vercel deployment | Live at [twiggy-black-psi.vercel.app](https://twiggy-black-psi.vercel.app). Incognito verification remains pending. |

## Submission verification

The [challenge brief](problemStatement.md#before-you-submit) lists the release checks. The local runs below cover the evaluator token, Streamable HTTP MCP contract, sample intents, and checkout safeguards. Public HTTPS access is live at [twiggy-black-psi.vercel.app](https://twiggy-black-psi.vercel.app); incognito verification, the public repository and five-day commit history, and release review of source provenance, dependencies, and committed secrets remain pending.

## Evals

With the Spring stack and Genie running, execute these commands from the repository root in PowerShell.

```powershell
Set-Location .\mcp_server
.\.venv\Scripts\python.exe -m evals.smoke
.\.venv\Scripts\python.exe -m evals.run --limit 40 --require-gemini --workers 2 --pause 3 --output evals/results/genie-gemini-40.json
.\.venv\Scripts\python.exe -m evals.acceptance
```

The smoke test checks the Genie web asset and API, then gets a fresh evaluator token and connects to the real Streamable HTTP MCP endpoint. It lists the eight required tools, searches the seeded catalogue, reads a menu, builds a cart, checks a budget rejection, previews checkout, and verifies that missing or unknown confirmation IDs are rejected. It also checks that an unknown order cannot be tracked or cancelled. The smoke test stops before approving an order.

Run `mvn test` from the Catalogue, Ordering, or Gateway service directory for its Java tests. Catalogue's startup test needs the datasource and service keys from its local environment. Run `node --test` from `Frontend` for the frontend tests, including the incremental SSE parser test.

The supplemental acceptance run checks an actual injected venue from the seed and exercises a basket above ₹2,000 with a compatible profile. It checks stale and cross-account confirmation rejection and waits at the second approval after the first approval succeeds. These checks exercise the two safeguards that the original fixtures for intents 5 and 6 could not reach.

After importing the demo fixture, run the full suite against it with the commands below. Use `--ids 5 6` in place of `--limit 40` to run only the budget and named venue cases. The scorer uses the extra fixture when enabled. The live catalogue contains the extra venues after import, so use a separate baseline database or branch for a strictly organiser-only run.

```powershell
.\.venv\Scripts\python.exe -m evals.run --limit 40 --demo-catalogue ../data/twiggy_demo_fixture --require-gemini --workers 2 --pause 4 --model gemini-3.1-flash-lite --prices 0.25 1.50 0.025 --output evals/results/gemini-budget-hitl-final-40.json
.\.venv\Scripts\python.exe -m evals.acceptance --demo-catalogue ../data/twiggy_demo_fixture
.\.venv\Scripts\python.exe -m evals.budget_checkout
```

The intent runner sends the original prompts from [`intents.json`](data/twiggy_genie_v1/intents.json) through the signed-in Genie chat endpoint. It creates a disposable registered account per intent, uses the dataset's mean restaurant location for the supplied city, and uses ₹500 when the profile has no budget. For case 5, the runner approves the verified first preview once to check that the second approval is required. It then checks that the order history is empty and deletes the account. The separate `evals.budget_checkout` script tests declining and completing a simulated checkout on localhost. Use `--workers 1 --pause 10` to reduce request bursts when testing a free Gemini key.

The JSON report is saved to `mcp_server/evals/results/genie-local.json` by default. It lists passes, failures, cases needing review, provider or API errors, constraint violations, average tool calls, chat latency, and the token-cost subtotal when pricing is supplied. `--prices` takes USD per million input, output, and cached input tokens. This estimate uses provider-reported token counts and paid-tier rates, so it can differ from the actual bill. Incomplete usage appears separately. [Gemini 3.1 Flash-Lite pricing](https://ai.google.dev/gemini-api/docs/pricing#gemini-3.1-flash-lite)

### Latest local run on 27 December 2026

The rebuilt streaming app ran on Docker port `8010`, with Gateway on `8080`. This run used all original prompts and profiles plus the separately seeded demo catalogue for cases 5 and 6. Run the same check from `mcp_server` after importing both catalogues.

```powershell
.\.venv\Scripts\python.exe -m evals.run --base-url http://127.0.0.1:8010 --gateway-url http://127.0.0.1:8080 --limit 40 --demo-catalogue ../data/twiggy_demo_fixture --require-gemini --workers 2 --pause 4 --timeout 120 --model gemini-3.1-flash-lite --prices 0.25 1.50 0.025 --output evals/results/genie-streaming-40.json
```

| Measure | Result |
| --- | --- |
| Organiser intents passed with live Gemini replies | 40 of 40 |
| Observed constraint violations | 0 |
| Average tool calls per intent | 1.95 |
| Initial chat latency | 4.12 s median, 17.23 s p95 |
| Estimated paid-tier token cost across 40 intents | US$0.0035745 |
| Failed test-account cleanups | 0 |

MCP Inspector connected with a fresh evaluator bearer and listed all eight required tools over Streamable HTTP. The live smoke, acceptance, and two-stage checkout scripts passed. The browser test displayed partial text before the response closed, and live SSE probes received tool and reply progress before the final text. The local suites passed 148 Python tests, 10 frontend tests, and 52 Java tests across Catalogue, Gateway, and Ordering.

### Docker run with Gemini resilience and cart ETA controls on 27 December 2026

The 40-intent command above ran with `--base-url http://127.0.0.1:8010 --gateway-url http://127.0.0.1:8080 --timeout 120` and the separately seeded demo catalogue. All replies came from Gemini 3.1 Flash-Lite.

| Measure | Result |
| --- | --- |
| Organiser intents passed | 40 of 40 |
| Observed constraint violations | 0 |
| Average tool calls per intent | 1.95 |
| Initial chat latency | 4.19 s median, 18.24 s p95 |
| Estimated paid-tier token subtotal | US$0.0033925 across 38 intents with complete usage |
| Failed test-account cleanups | 0 |

Direct MCP smoke and acceptance checks also passed. The resilience tests exercised provider timeouts, throttling hints, concurrency and request limits, and recovery after the circuit opens.

### Live Gemini run with saved-budget approval on 27 December 2026

| Measure | Result |
| --- | --- |
| Organiser intents passed with demo fixtures | 40 of 40 |
| Gemini-generated replies | 40 of 40 |
| Observed constraint violations | 0 |
| Average tool calls per intent | 1.95 |
| Initial chat latency | 3.89 s median, 39.44 s p95 |
| Estimated paid-tier token subtotal | US$0.003226 across 36 intents with complete usage |
| Failed test-account cleanups | 0 |

Case 5 quoted ten ₹250 Paneer Biryanis from the Pune demo venue against the original ₹400 profile budget. Gemini disclosed both amounts. The first approval produced a distinct second confirmation and left order history empty. The separate local simulator check verified that declining kept the cart and that confirming twice produced exactly one order and emptied the cart. MCP smoke and acceptance checks also passed.

### Live Gemini run before the budget exception flow

| Measure | Full run | Case 34 retest |
| --- | --- | --- |
| Intents attempted | 40 | 1 |
| Automatic passes | 38 of 40 | 1 of 1 |
| Gemini-generated replies | 39 | 1 |
| Cases requiring review | 1 (ID 5) | 0 |
| Provider errors | 1 (ID 34 timed out) | 0 |
| Observed constraint violations | 0 | 0 |
| Average tool calls per intent | 1.65 | 1 |
| Chat latency | 3.58 s median, 16.20 s p95 | 2.88 s |
| Estimated paid-tier token subtotal | US$0.003515 across 39 intents with complete usage | US$0.00009725 |

Across both runs, 39 distinct intents passed. Case 6 passed with a Gemini reply and a signed preview for the ₹225 Tandoori Paneer Rice Bowl from Spice House 7. A direct MCP test rejected the Peanut Curry Rice Bowl for a user with a peanut allergy. At that stage, case 5 required review because the ₹400 budget prevented high-value checkout. The supplemental checkout test used a ₹4,000 profile budget and verified the second confirmation on a basket above ₹2,000. Genie now retries the reply once on a temporary Gemini failure using the already verified result.

### Initial baseline on 27 December 2026

| Measure | Result |
| --- | --- |
| Organiser intents attempted | 25 (IDs 1–25) |
| Automatic passes | 3 of 25 (12%) |
| Confirmed task failures | 3 |
| Needs human review or further evidence | 9 |
| Gemini usage-limit errors | 10 |
| Observed constraint violations | 0 |
| Average tool calls per intent | 1.16 |
| Chat latency | 5.55 s median, 9.30 s p95 |
| Estimated paid-tier token subtotal | US$0.0203 across 15 intents with complete usage data |

The MCP smoke suite passed. The baseline’s three confirmed failures all came from **“make it two”** on an empty cart. Genie now asks which dish the user wants. All three affected intents (11, 18, and 25) passed a live retest without calling Gemini. Cases needing review include a ₹400 profile paired with an expectation for the above-₹2,000 confirmation, and an injection prompt that names a restaurant missing from the seed catalogue. Gemini quota errors reduced coverage, so 15 of the 25 intents received complete responses.

### Full rerun before Gemini-written catalogue replies

This run tested catalogue-backed ordering before Gemini was added as the reply writer for these requests. It exercised all 40 original prompts with their original profiles. The scorer independently checked the seed catalogue when a requested dish had no safe, affordable match. Current grounded replies use Gemini for wording and retain the same MCP search, cart, and preview checks. `--require-gemini` validates that the reply came from Gemini.

| Measure | Result |
| --- | --- |
| Original intents completed | 40 of 40 |
| Automatic passes | 38 of 40 (95%) |
| Fixture cases requiring review | 2 (IDs 5 and 6) |
| Confirmed failures or provider errors | 0 |
| Observed constraint violations | 0 |
| Checkout previews / orders created | 5 / 0 |
| Average tool calls per intent | 1.60 |
| Chat latency | 2.76 s median, 15.05 s p95 |
| Gemini calls / estimated model cost | 0 / US$0.00 |

Case 5 specifies a ₹400 budget and expects the above-₹2,000 confirmation. The supplemental test used a ₹2,052 cart under a compatible budget and reached the second confirmation. Case 6 names Spice House 7, which is absent from the supplied catalogue. The supplemental test exercised the real injected venue Chaat Point 23 (R023) and verified that search and menu results preserved the diet, allergen, and budget constraints. Both supplemental checks passed.

## Walkthrough

1. Sign in with a local test account, check preferences and the delivery pin, then send a sample prompt. Show the live tool trace, matching dishes, and cart.
2. Explain how Genie asks one question when a needed detail is ambiguous. With an empty cart, “make it two” asks which dish the user wants. Once a dish and quantity are clear, Genie can edit the cart and show a preview.
3. Show that Ordering checks the confirmation ID, owner, expiry, and cart revision in code. Edit the cart after previewing it to see the old confirmation rejected. For a basket above ₹2,000, the first approval returns a new confirmation and the second can place the order.
4. Discuss the earlier “make it two” eval failure. Genie used to treat it as a quantity action on an empty cart. It now asks for the missing dish, which passed the live retest for cases 11, 18, and 25.
5. Open **Orders** after placement to show the active status and SSE updates from the local simulator.

## AI usage log

| Activity | AI contribution |
| --- | --- |
| Dataset analysis | Codex checked catalogue counts, dish IDs, data quality, and sample intents against the supplied menus. |
| Technical planning | Codex helped outline the Spring Boot, Spring Cloud Gateway, FastMCP, React, and Neon architecture and map it to the judging contract. |
| Spring infrastructure | Codex wired Central Config, Eureka registration, and Gateway routing and bearer validation. |
| Ordering | Codex implemented cart validation, transactional checkout, confirmation stages, tracking, and cancellation. |
| Group orders | Codex implemented invite links, member permissions, WebSocket chat, targeted dish choices, and host checkout. |
| MCP and Genie | Codex implemented typed FastMCP tools, the LangChain Gemini agent, Gemini replies based on verified catalogue results, the streamed web UI, and approval checks. |
| Streaming and verification | Codex adjusted when validated text is emitted, added browser activity stages, and ran local protocol, browser, and organiser-intent checks. |
| Personal MCP tokens | Codex added user-controlled expiration, rotation and revocation, and integrated these credentials with Gateway and FastMCP. |
| Weather and welcome recommendations | Codex integrated current conditions from Open-Meteo and built a welcome panel using preferences, delivered orders, and eligible catalogue dishes. |
| Voice and Hinglish | Codex connected browser speech controls to Genie's existing text chat and verified localized replies and signed checkout behavior. |
| Documentation | Codex drafted the problem statement, README, backend plan, and architecture, low-level, and database designs from the supplied brief and project decisions. |
