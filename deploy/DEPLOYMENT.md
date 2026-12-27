# Run Twiggy on a Compose host and publish the standalone group-order page

For the full Genie web app, Spring Commerce API, and `/mcp` on Vercel, use the [personal-PC and GitHub deployment guide](vercel/GITHUB-DEPLOYMENT.md). It also includes the local Docker build and Docker Hub publishing commands.

Vercel Hobby serves the Twiggy group-order page on a free `*.vercel.app` address and forwards `/api/*` over HTTPS to Gateway. Docker Compose runs the six Spring services and the Python Genie service. Spring uses Neon for PostgreSQL. [Vercel Hobby](https://vercel.com/docs/plans/hobby) · [Generated Vercel URLs](https://vercel.com/docs/deployments/generated-urls) · [Vercel and Docker Compose](https://vercel.com/i/can-you-run-docker-compose-on-vercel)

The commands below make the Spring stack and group-order page reachable. The Compose `genie` service serves the React app and FastMCP at `http://127.0.0.1:8000/` and `http://127.0.0.1:8000/mcp` on the host. The Vercel static-site script packages the Gateway group-order page. [Build and run with Docker Compose](../README.md#build-and-run-with-docker-compose)

## Keep the links live through judging

Share the **production project domain** listed in Vercel under **Settings → Domains** after running `vercel deploy --prod`. Vercel protects the deployment behind that production alias from its normal retention cleanup. The API must also stay reachable for sign-in, menus, and checkout to work. [Vercel production URLs](https://vercel.com/docs/deployments/generated-urls) · [Vercel retention exceptions](https://vercel.com/docs/deployment-retention#exceptions-to-the-retention-policy)

For a multi-week judging window, use an always-on Linux host for Docker Compose. You can use Tailscale Funnel on that host to get a public HTTPS address without buying a domain. Check that the host's allowance or credits cover the whole judging period if you are using a free or trial VM. A personal PC works while it stays connected, awake, and running Docker and Funnel. Before submitting, test sign-in and the seeded menu through the production Vercel URL from an incognito window on a separate network.

## Free demo from your personal PC

Start Docker Desktop on your personal PC and open PowerShell at the Twiggy repository root. Load the seven images if you brought an archive, or use `./deploy/docker/build-images.ps1` if you brought the source and want to build them there. If the images are already on Docker Hub, set `TWIGGY_IMAGE_PREFIX` to your Docker Hub namespace followed by `/twiggy`, set `TWIGGY_IMAGE_TAG` to the tag you published, then run `docker compose pull`. Configure the five service `.env` files on your PC. [Runtime credentials](../README.md#runtime-credentials)

If your configured Catalogue database is empty, seed it once with `docker compose run --rm --no-deps -e SPRING_PROFILES_ACTIVE=seed -e SPRING_MAIN_WEB_APPLICATION_TYPE=none catalogue-service`. Start the stack and open `http://localhost:8080/group-orders.html` to check Gateway locally.

```powershell
docker compose up -d
docker compose ps
```

Install Tailscale on your personal PC and sign in to its free Personal plan. Open an administrator PowerShell window and run Funnel against Gateway. On the first run, follow the browser prompt to enable Funnel on your personal Tailscale network. [Windows installation](https://tailscale.com/docs/install/windows) · [Free Personal plan](https://tailscale.com/docs/account/manage-plans/free-plans-discounts) · [Funnel setup](https://tailscale.com/docs/features/tailscale-funnel)

```powershell
tailscale funnel http://127.0.0.1:8080
```

The command prints a public HTTPS origin such as `https://twiggy-pc.your-tailnet.ts.net`. Open `/group-orders.html` on that origin to verify it. Use the printed HTTPS origin in [Deploy the web page to Vercel](#deploy-the-web-page-to-vercel). Vercel serves the page at its generated `*.vercel.app` address.

Keep your personal PC awake, Docker Desktop running, and the Funnel terminal open while judges use the app. When the demo is over, press **Ctrl+C** in the Funnel terminal. Run `docker compose down` to stop Twiggy on your PC.

## Optional Linux host deployment

Use this path if the backend needs to stay online while your personal PC is off.

### Publish the images from your personal PC

Open PowerShell in the Twiggy repository root with Docker Desktop running in Linux-container mode. Use your own Docker Hub namespace and the same image tag throughout this guide. The examples use `1.0`.

If you brought the image archive to this PC, load it first.

```powershell
docker image load -i .\twiggy-images.tar
```

If you brought the source, build the images instead. This requires Java 21 and Maven on your personal PC.

```powershell
.\deploy\docker\build-images.ps1
```

Sign in to Docker Hub on your personal PC, then run the publishing script. Replace `your-dockerhub-namespace` with your Docker Hub username or an organization you can push to.

```powershell
docker login
.\deploy\docker\publish-images.ps1 -DockerHubNamespace 'your-dockerhub-namespace'
```

The script uses the seven images in `compose.yaml` and publishes them under `<namespace>/twiggy-<service>:<tag>`. For example, Genie is `<namespace>/twiggy-genie:1.0`. If you built the source images with custom `TWIGGY_IMAGE_PREFIX` or `TWIGGY_IMAGE_TAG` values, set the same values in PowerShell before publishing.

### Start Spring on a Linux Docker host

Use a personal Linux x86-64 VM for the existing `linux/amd64` images and install [Docker Engine and the Compose plugin](https://docs.docker.com/engine/install/ubuntu/). If you are eligible for the AWS Free account plan, its EC2 credits are one option. Check the estimate and your remaining credits before starting the VM, since the offer ends when its time or credits run out. [EC2 Free Tier](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-free-tier-usage.html)

Put this same Twiggy checkout in `~/twiggy` on the VM using your approved transfer method. The VM needs `compose.yaml`, `deploy/docker/`, `config-repo/`, the dataset folder, and the service credential templates.

```bash
ssh your-vm-user@your-vm-ip
cd ~/twiggy
```

Create each runtime env file if it is missing. Fill `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` for the Catalogue, User, and Ordering databases. Use the same signing secret and shared keys in the corresponding files. [Runtime credentials](../README.md#runtime-credentials)

```bash
for service in catalogueService userService orderingService gatewayServer mcp_server; do
  if [ ! -f "$service/.env" ]; then
    cp "$service/.env.example" "$service/.env"
  fi
  chmod 600 "$service/.env"
done

nano catalogueService/.env
nano userService/.env
nano orderingService/.env
nano gatewayServer/.env
nano mcp_server/.env
```

Set the registry namespace and image tag in the same terminal. If your Docker Hub images are private, run `docker login` on the VM before pulling them.

```bash
export TWIGGY_IMAGE_PREFIX='your-dockerhub-namespace/twiggy'
export TWIGGY_IMAGE_TAG='1.0'
export COMPOSE_FILE='compose.yaml'
```

If you already own an API hostname and want to use Caddy, point its DNS record to the VM and allow inbound TCP ports `80` and `443`. Then run the following two commands before pulling and starting the stack. For the no-domain Funnel setup, continue with `COMPOSE_FILE` set to `compose.yaml`. [Caddy automatic HTTPS](https://caddyserver.com/docs/automatic-https)

```bash
export TWIGGY_API_DOMAIN='api.example.com'
export COMPOSE_FILE='compose.yaml:deploy/docker/compose.https.yaml'
```

```bash
docker compose config --quiet
docker compose pull
```

If the target Catalogue database is empty, import the dataset once. Skip this command if you are using the same Catalogue database that already has the 120 restaurants and 3,000 dishes.

```bash
docker compose run --rm --no-deps \
  -e SPRING_PROFILES_ACTIVE=seed \
  -e SPRING_MAIN_WEB_APPLICATION_TYPE=none \
  catalogue-service
```

Start the backend. With the base Compose file, Gateway is available on the VM at `http://127.0.0.1:8080`.

```bash
docker compose up -d
docker compose ps
```

For a deployment that must survive restarts, on a systemd Linux host enable Docker at boot. Once `docker compose ps` shows the service containers are up, set the restart policy on the containers in this Compose project. Reapply the policy if Compose recreates the containers. [Docker restart policies](https://docs.docker.com/engine/containers/start-containers-automatically/)

```bash
sudo systemctl enable --now docker
docker update --restart unless-stopped $(docker compose ps -q)
```

For the no-domain option, [install Tailscale on the VM](https://tailscale.com/docs/install/linux) and sign in with your personal account. Start Funnel in the background and follow the first-run approval prompt. Copy the printed public `*.ts.net` URL. Funnel resumes after Tailscale restarts when started with `--bg`. [Tailscale Funnel CLI](https://tailscale.com/docs/reference/tailscale-cli/funnel#effects-of-rebooting-and-restarting)

```bash
sudo systemctl enable --now tailscaled
sudo tailscale funnel --bg http://127.0.0.1:8080
tailscale funnel status
```

Once Eureka has registered the services, verify Gateway using the HTTPS origin from Funnel or Caddy. This smoke request creates a test profile and prints the status without exposing the token.

```bash
TWIGGY_API_ORIGIN='https://twiggy-vm.your-tailnet.ts.net'

curl --fail --silent --show-error --output /dev/null --write-out 'HTTP %{http_code}\n' \
  --header 'Content-Type: application/json' \
  --data '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}' \
  "${TWIGGY_API_ORIGIN}/api/eval/token"
```

Expect `HTTP 200`. If Gateway is unavailable, check `docker compose logs --tail=100 gateway-server` and `tailscale funnel status`. On the Caddy path also check DNS, the VM firewall, and `docker compose logs --tail=100 caddy`. Keep the running stack available while Vercel serves the frontend.

## Deploy the web page to Vercel

Install Node.js on your personal PC. In PowerShell at the Twiggy repository root, replace the example URL below with the HTTPS origin printed by Funnel or supplied by your Gateway host. The script prepares a separate static Vercel project with the group-order page and an `/api/*` rewrite. Keep the Neon credentials and service keys on the machine running Docker. [Vercel external rewrites](https://vercel.com/docs/routing/rewrites#rewrites-to-external-origins)

```powershell
.\deploy\vercel\prepare-site.ps1 -BackendUrl 'https://twiggy-pc.your-tailnet.ts.net'
npx.cmd --yes vercel@latest login
npx.cmd --yes vercel@latest deploy --prod --cwd .\gatewayServer\target\vercel-site
```

If the CLI asks for a scope, choose your personal Vercel Hobby account. Create or select the Twiggy web project and use the **Other** framework preset for this static page. Use the generated `*.vercel.app` address. [Vercel CLI deployment](https://vercel.com/docs/projects/deploy-from-cli)

Open the printed Vercel URL in an incognito window and sign in with a Twiggy account from the deployed User database. Test that you can open a seeded restaurant's menu and create a group order. If the Spring API address changes, rerun `prepare-site.ps1` with the new HTTPS origin and redeploy the same Vercel project.
