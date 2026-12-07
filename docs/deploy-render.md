# Deploying Pulse Trade on Render

On Render, Pulse Trade runs as **one web service**: Spring Boot serves the website, the API and
the WebSocket from one address. It uses **one Render Postgres database**. Both are described in
[`render.yaml`](../render.yaml) (a Render "Blueprint"), so Render creates them for you.

| File | Purpose |
|---|---|
| `render.yaml` | Blueprint: web service + database + environment variables |
| `render.Dockerfile` | Builds the React site and the backend into one image |
| `deploy/render/start.sh` | Turns Render's `DATABASE_URL` into the JDBC settings Spring needs |

`docker-compose.yml` (separate nginx frontend, Prometheus, Grafana) is unchanged and still the
way to run everything locally.

## 1. Put the project on GitHub

Render deploys from a Git repository (GitHub, GitLab or Bitbucket).

```bash
git init
git add .
git commit -m "Pulse Trade"
# create an empty repository on github.com, then:
git remote add origin https://github.com/<you>/pulse-trade.git
git push -u origin main
```

`.env` (your local secrets) is in `.gitignore`, so it is never uploaded. Check that
`git status` doesn't list it before you push.

## 2. Make password hashes for your traders

Passwords are stored as bcrypt hashes, never as plain text. For each user, pick a new password.
Don't reuse the demo `alice123`: the site will be public. Then hash it (Docker Desktop must be running):

```bash
docker run --rm httpd:2.4-alpine sh -c "htpasswd -nbBC 10 x YourNewPassword | cut -d: -f2 | sed s/2y/2a/"
```

This works in PowerShell and bash. Use only letters and digits in the password, so the shell
leaves it alone. Put `{bcrypt}` in front of the output, e.g. `{bcrypt}$2a$10$abc...`.

## 3. Create the Blueprint on Render

1. Sign in at <https://dashboard.render.com> and connect your GitHub account.
2. Click **New → Blueprint** and pick the repository. Render reads `render.yaml`.
3. It asks for the values marked `sync: false`. Paste the hashes from step 2:
   - `OME_SECURITY_USERS_0_PASSWORD`: alice's `{bcrypt}...` hash
   - `OME_SECURITY_USERS_1_PASSWORD`: bob's `{bcrypt}...` hash
4. Click **Apply**. Render creates the database, generates `JWT_SECRET`, builds the image
   (about 5–10 minutes the first time), and starts the service.
5. When the service shows **Live**, open its address, e.g. `https://pulse-trade.onrender.com`.
   Sign in, deposit virtual funds in the Portfolio, and trade.

Every `git push` to the main branch redeploys automatically.

## Free plan limits (from Render's docs)

| Limit | What it means here |
|---|---|
| Web service **spins down after 15 minutes without traffic** | The market maker pauses too. The next visit wakes it (about a minute); balances and orders are restored from the database. |
| **512 MB RAM** | Enough: tested locally with a 512 MB limit, using about 230 MB. |
| Free Postgres **expires after 30 days** (then a 14-day grace period), **1 GB**, no backups | Fine for a demo. To keep data, switch the database `plan` to a paid one. |

The market maker re-quotes all 9 markets every 2 seconds, and every quote is journaled, so the
database grows steadily. On the 1 GB free database, slow it down by adding an environment
variable on the service, e.g. `OME_MARKETMAKER_REFRESHINTERVAL=10s`.

For an always-on site, change the service's `plan: free` to `starter` in `render.yaml`.

## What is different from docker-compose

- No nginx: Spring Boot serves the site. Security headers come from Spring Security.
- `/actuator/prometheus` and detailed health are switched off by environment variables, since
  nothing sits in front of the app to hide them.
- Prometheus and Grafana are not deployed. Render's dashboard shows logs, CPU and memory.
