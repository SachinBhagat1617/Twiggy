# Deploy Twiggy from GitHub to Vercel

Start in PowerShell on your personal Windows PC. Steps 1 and 2 build the local stack and publish its images to Docker Hub. Steps 3 through 6 deploy the hosted app. For a Vercel-only deployment, start at Step 3 with a seeded Catalogue database. Vercel builds the hosted images from the GitHub source. [Vercel container builds](https://vercel.com/docs/functions/runtimes/container)

[Vercel Services](https://vercel.com/docs/services) runs Gateway, User, Catalogue, Ordering, and Genie as five HTTP services in one project. Genie builds the React app and serves it alongside FastMCP. Neon stores the data. The local Compose stack uses Eureka and Config Server. The hosted `vercel` profile uses private Vercel bindings and container settings. [Service bindings](https://vercel.com/docs/services/bindings) · [Container runtime](https://vercel.com/kb/guide/docker)

| Public path | Service |
| --- | --- |
| `/`, `/genie`, `/genie/*`, `/health` | Genie |
| `/mcp` | FastMCP in Genie |
| `/api/*`, including `POST /api/eval/token` | Gateway |

User, Catalogue, and Ordering are reachable through bindings inside the deployment. Gateway checks the caller's identity and forwards the existing service credentials. Each rewrite preserves the original request path. [Service routing](https://vercel.com/docs/services/routing)

## 1. Build and run on your personal PC

Open your latest reviewed Twiggy checkout. Use Docker Desktop in Linux-container mode on your personal PC, or Rancher Desktop with the Moby engine. Install Java 21 and Maven for the Compose build script. Run these commands from the repo root. `docker info` should print `linux` and Maven should report Java 21. [Local Compose setup](../../README.md#build-and-run-with-docker-compose)

```powershell
docker info --format '{{.OSType}}'
docker compose version
mvn -version

$env:TWIGGY_IMAGE_PREFIX = 'twiggy'
$env:TWIGGY_IMAGE_TAG = '1.0'
.\deploy\docker\build-images.ps1
```

Copy any missing local environment files from their templates. Fill the Neon JDBC settings for User, Catalogue, and Ordering, the shared Twiggy keys, and Genie's Gemini key. Keep real values in the local files. [Runtime credentials](../../README.md#runtime-credentials)

```powershell
foreach ($service in 'userService', 'catalogueService', 'orderingService', 'gatewayServer', 'mcp_server') {
    $envFile = Join-Path $service '.env'
    if (-not (Test-Path -LiteralPath $envFile)) {
        Copy-Item -LiteralPath (Join-Path $service '.env.example') -Destination $envFile
    }
}
```

If the local Catalogue database is empty, seed it once. Then start Compose and open `http://127.0.0.1:8000/`. Test signup and a menu request before publishing the images.

```powershell
docker compose run --rm --no-deps -e SPRING_PROFILES_ACTIVE=seed `
    -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service
docker compose up -d
docker compose ps
```

## 2. Publish the Compose images to Docker Hub

In Docker Hub, create the repositories you intend to publish under your personal namespace. Use `docker compose config --images` to see the names before the `:1.0` tags, such as `twiggy-genie`. Choose their visibility after reviewing what they contain. Replace `your-dockerhub-username` with your own namespace and run these commands on your personal PC. The script tags and pushes all seven images from Step 1. Check the **Tags** view on Docker Hub for the `1.0` tags. [Docker Hub image push](https://docs.docker.com/docker-hub/repos/manage/hub-images/push/) · [Repository visibility](https://docs.docker.com/learn/content/share-your-image-on-docker-hub/)

```powershell
docker login
.\deploy\docker\publish-images.ps1 -DockerHubNamespace 'your-dockerhub-username'
```

The script uses one repository per image, such as `<username>/twiggy-genie:1.0`. Docker Hub Personal includes one private repository. Review the source and image contents before publishing seven public repositories. Another Compose host can use these images with `TWIGGY_IMAGE_PREFIX=<username>/twiggy` and `TWIGGY_IMAGE_TAG=1.0`. The Vercel deployment uses Step 5 to build its own five images from GitHub. [Docker Hub usage limits](https://docs.docker.com/docker-hub/usage) · [Vercel container builds](https://vercel.com/docs/functions/runtimes/container)

## 3. Prepare the hosted Neon databases

Use separate databases for User, Catalogue, and Ordering. Use a separate Neon branch or separate databases for Preview so tests stay isolated from Production. Flyway applies migrations at startup. Seed each target Catalogue database once with the [Catalogue import](../../README.md#catalogue-import) or the Compose commands below, using the same Linux container engine as Step 1. If you are already using a seeded Catalogue database for this deployment, you can continue to Step 4.

Create a temporary file outside the repository with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` for the intended Catalogue database. The regular `catalogueService/.env` supplies the service keys for the local image. From the repository root, run the following. Replace the temporary file path with your own. [Neon JDBC settings](../../README.md#local-setup) · [Compose run](https://docs.docker.com/reference/cli/docker/compose/run/)

```powershell
$seedEnvironment = 'C:\path\outside\repo\twiggy-catalogue-seed.env'
docker compose run --rm --no-deps --env-from-file $seedEnvironment `
    -e SPRING_PROFILES_ACTIVE=seed -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service
```

Expect `Imported 120 restaurants and 3000 dishes`. To reproduce the local 40-intent demo run, import the separate demo fixture into that same test database afterwards. [Evaluation fixtures](../../README.md#evals)

```powershell
$demoDir = (Resolve-Path .\data\twiggy_demo_fixture).Path
docker compose run --rm --no-deps --env-from-file $seedEnvironment `
    -v "${demoDir}:/twiggy-demo:ro" -e TWIGGY_DATA_DIR=/twiggy-demo `
    -e SPRING_PROFILES_ACTIVE=seed -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service
```

## 4. Set the Vercel project variables

Use the [environment template](.env.example) in **Project Settings → Environment Variables**. Set values for Preview and Production with the database and credentials for each environment. Store credentials and keys as sensitive variables. Environment changes apply to the next deployment. [Managing environment variables](https://vercel.com/docs/environment-variables/managing-environment-variables)

| Variables | Values |
| --- | --- |
| `PORT`, `SPRING_PROFILES_ACTIVE` | `8000`, `vercel` |
| `TWIGGY_USER_DB_URL`, `TWIGGY_USER_DB_USERNAME`, `TWIGGY_USER_DB_PASSWORD` | User Neon JDBC connection and credentials |
| `TWIGGY_CATALOGUE_DB_URL`, `TWIGGY_CATALOGUE_DB_USERNAME`, `TWIGGY_CATALOGUE_DB_PASSWORD` | Seeded Catalogue Neon JDBC connection and credentials |
| `TWIGGY_ORDERING_DB_URL`, `TWIGGY_ORDERING_DB_USERNAME`, `TWIGGY_ORDERING_DB_PASSWORD` | Ordering Neon JDBC connection and credentials |
| `TWIGGY_JWT_SECRET` | Shared by User, Gateway, and Genie. It must decode from Base64 to at least 32 bytes. |
| `TWIGGY_USER_GATEWAY_KEY`, `TWIGGY_CATALOGUE_GATEWAY_KEY`, `TWIGGY_ORDERING_GATEWAY_KEY`, `TWIGGY_ORDERING_UPSTREAM_KEY` | Four distinct standard Base64 encodings of 32 random bytes |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | Google AI Studio key and `gemini-3.1-flash-lite`, the default model |

Vercel supplies `TWIGGY_USER_URL`, `TWIGGY_CATALOGUE_URL`, `TWIGGY_ORDERING_URL`, and `TWIGGY_GATEWAY_URL` from the bindings in [`vercel.json`](../../vercel.json). Leave `TWIGGY_MCP_URL` unset to keep Genie's in-process connection to FastMCP. The Genie image bundles the React build at the path FastAPI expects. [Genie Dockerfile](../../mcp_server/Dockerfile)

## 5. Import the reviewed branch

1. Run `git remote -v` in your personal checkout and verify the remote is your own Twiggy GitHub repository. Review what you are publishing for secrets and any outstanding license findings. Commit the reviewed source and deployment files with your personal Git identity, then run `git push -u origin HEAD` to publish that branch. [Submission checklist](../../problemStatement.md#before-you-submit)
2. In your personal **Hobby** workspace, choose **New Project → Import Git Repository** and select Twiggy. Keep **Root Directory** at the repository root so Vercel reads `vercel.json` and Genie can build from both `Frontend/` and `mcp_server/`. Enter the Step 4 variables before starting the build. [Vercel for GitHub](https://vercel.com/docs/git/vercel-for-github)
3. Use a non-production branch to check Preview settings. A first project import can build the configured production branch immediately. If you are still validating the setup, use test databases for that first deployment, then configure production credentials and redeploy before sharing the link. [Deployment environments](https://vercel.com/docs/deployments/environments)

## 6. Verify the hosted app

Open the app, sign up, find a dish, and add it to the cart. Check that tool activity and partial text appear while chat is streaming. Preview the cart, approve it, and check that the order appears and updates in the Orders view. Test the second approval for a basket above ₹2,000 and open a group invite from a second account.

From the repo root in PowerShell, replace the example URL with your deployment origin. Use a URL accessible to your test client. [Deployment protection](https://vercel.com/docs/deployment-protection)

```powershell
$twiggyOrigin = 'https://your-twiggy-project.vercel.app'
Invoke-RestMethod "$twiggyOrigin/health"
Set-Location .\mcp_server
.\.venv\Scripts\python.exe -m evals.smoke --base-url $twiggyOrigin
```

Use the [evaluator token and MCP Inspector steps](../../README.md#evaluator-access-and-test-logins) with the same origin. Connect to `/mcp`. For the full hosted eval, set both `--base-url` and `--gateway-url` in the [40-intent command](../../README.md#latest-local-run-on-27-december-2026) to the hosted origin. Include `--demo-catalogue` only with the corresponding fixture loaded.

After the deployment has been idle, repeat sign-in, a menu request, and a chat request to check cold starts. Before submitting, open the default production domain from **Settings → Domains** in incognito. Verify the required endpoints from that domain, then share it and its `/mcp` URL. [Production URLs](https://vercel.com/docs/deployments/generated-urls) · [Hobby usage limits](https://vercel.com/docs/plans/hobby)

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Container exits or times out | Confirm `PORT=8000`, `SPRING_PROFILES_ACTIVE=vercel`, and the service's database settings. Look for Flyway or Neon startup errors in runtime logs. |
| Menu is empty | Check that the same Catalogue database and branch were used for seeding and Vercel. |
| Gateway returns `503` or Commerce returns `403` | Check the service bindings and the Gateway and Ordering service keys. |
| `/mcp` shows a Vercel sign-in page | Check the production domain's protection settings. MCP requests still need a Twiggy evaluator or personal MCP bearer. |
| Chat fails while Commerce works | Check `GEMINI_API_KEY` and its project's quota. Test SSE on the public domain with a client that reads the stream incrementally. |

Use **Logs** for container output and **Deployments → Build Logs** for failing builds. The Docker file-rotation policy applies to local Compose. [Runtime logs](https://vercel.com/docs/logs/runtime) · [Build logs](https://vercel.com/docs/deployments/logs)
