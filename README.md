# Zero-Downtime Database Migration Platform

An Order Management System that changes the shape of its own database while it
keeps serving traffic.

The specific change is the one every real system eventually needs. Orders start
out storing the customer's name as free text on every row:

```
orders(id, customer_name, amount, status, created_at)
```

and they need to end up pointing at a normalised customer instead:

```
orders(id, customer_id → customers.id, amount, status, created_at)
```

The naive way to do that is a maintenance window: stop the app, run an `ALTER
TABLE`, deploy new code, start the app. This project does it with **no
maintenance window, no dropped request, and no restart of the running
application** — using the expand-contract pattern, two application versions
against one database, and an Nginx blue/green switch.

A load generator hammers the API from before the first migration until after the
last one. The number it reports at the end is the whole point:

```
requests sent       12684
succeeded           12684
failed              0
availability        100.000%
total outage        0ms across 0 window(s)
```

---

## Why this is not a CRUD project

There is a CRUD API in here, but it is the least interesting part. What the
project actually demonstrates:

**Flyway changes the database. Deploying a jar changes the application. They are
separate.** Nothing in this project migrates on startup — `spring.flyway` is
absent from both services and `ddl-auto` is `none`. Migrations are explicit
external commands. That separation is the entire reason two application versions
can run against one database at the same time.

**A schema change is safe if, and only if, both the old and new code are correct
against it.** `V2` only adds a nullable column, so BLUE v1 — which has never
heard of `customer_id` — is unaffected by it. That is what makes the expand step
safe to run against a live system.

**Backfilling is a batch job, not a `findAll()`.** The backfill walks the table
in 1,000-row batches by keyset pagination, commits each batch in its own
transaction, is resumable, and is idempotent (`where customer_id is null`).
Loading a million rows into a list and saving them in one transaction is how you
turn a migration into an incident.

**Dual-write is why traffic moves to GREEN *before* the backfill.** The moment
GREEN takes traffic it writes both columns in one INSERT, one transaction — so
every new order is already migrated and the set of un-migrated rows can only
shrink. Cut over *after* the backfill instead and you deadlock: BLUE keeps
minting `customer_id`-less rows faster than you verify them away, and the count
never reaches zero. Serving from GREEN early is safe because it still *reads* the
legacy `customer_name`, which every row already has; and because it still
*writes* `customer_name` too, BLUE stays a valid rollback target.

**Verification gates the *read* switch, not the traffic switch.**
`MigrationVerificationService` counts in the database, never in the job's own
counters, and returns `safeToCutOver: false` if a single order is unmigrated, if
any `customer_id` points at a missing customer, or if the old and new
representations disagree. GREEN refuses to flip its reads to `customers.name`
while that flag is false — reading the new column before every order resolves
would return blank customers, silently. Moving traffic is *not* what waits on
verification; reading the new column is.

**The old column is dropped last, and only once nothing reads it.** BLUE stopped,
dual-write off, verification green, and *then* `V4`.

---

## Architecture

```
                        ┌──────────────────────────┐
   browser / load  ───▶ │   Nginx  :80             │
   generator            │   one line of config     │
                        │   decides the target     │
                        └───────┬──────────┬───────┘
                                │          │
                    /api/ ──────┘          └────── /green/  (direct, for testing)
                          │
              ┌───────────▼────────────┐   ┌────────────────────────┐
              │  BLUE   order-service  │   │  GREEN  order-service  │
              │  v1     :8081          │   │  v2     :8082          │
              │                        │   │                        │
              │  knows only            │   │  dual-writes both,     │
              │  customer_name         │   │  backfills, verifies,  │
              │  never restarted       │   │  reads schema at runtime│
              └───────────┬────────────┘   └───────────┬────────────┘
                          │                            │
                          └──────────┬─────────────────┘
                                     ▼
                        ┌──────────────────────────┐
                        │  PostgreSQL  :5432       │
                        │  ONE database            │
                        │  schema version: Flyway  │
                        └──────────────────────────┘
                                     ▲
                        ┌────────────┴─────────────┐
                        │  Flyway (one-shot)       │
                        │  V1 → V2 → V3 → V4       │
                        │  run as explicit commands│
                        └──────────────────────────┘
```

Both applications point at the **same** database, so they see the same rows. That
is what makes the demo real rather than a simulation.

### The four schema versions

| Version | What it does | Safe while BLUE serves? |
|---|---|---|
| `V1` | Baseline: `orders.customer_name`, empty `customers` table | — |
| `V2` | **Expand.** `ADD COLUMN customer_id BIGINT` (nullable) + indexes | Yes — purely additive |
| `V3` | **Enforce.** Validate FK, `customer_id SET NOT NULL`, and `customer_name DROP NOT NULL` | Yes, but only after backfill |
| `V4` | **Contract.** `DROP COLUMN customer_name` | **No** — BLUE must be stopped first |

`V3`'s last line is the one people forget. Until `customer_name` stops being
`NOT NULL`, you cannot legally turn dual-write off — every INSERT would fail. The
migration that enables the *next* step is part of that step.

`V3` also avoids the two locks that make this migration dangerous in production:
the foreign key is added `NOT VALID` and validated in a second statement (so no
`ACCESS EXCLUSIVE` lock while it scans), and `SET NOT NULL` is preceded by a
validated `CHECK (customer_id IS NOT NULL)`, which lets PostgreSQL 12+ skip the
full table scan entirely.

### Why GREEN reads its own schema

`GREEN` has to be correct against four different schemas — expanded, backfilled,
enforced, and contracted — without being redeployed in between. So its order
write path is a `JdbcTemplate` DAO that inspects `information_schema.columns`
every few seconds and assembles its INSERT column list at runtime. A JPA entity
mapping a column that gets dropped would throw on the next request; this does
not. That is why the contract step needs no third deployment.

---

## Requirements

Docker Desktop is all you need for the standard path. Node is used only by the
load generator (there is a PowerShell fallback). Java 17 and Maven are needed
only if you want to run the services without Docker.

---

## Quick start

```powershell
.\scripts\demo-up.ps1
```

That brings up PostgreSQL, applies `V1` once, starts BLUE v1 on `:8081`, and
starts Nginx on `:80`. **GREEN is deliberately not started** — deploying it later,
next to a running BLUE, is one of the steps being demonstrated.

Then open **http://localhost/** and, in two more terminals:

```powershell
node scripts\traffic-monitor.js                # leave this running
.\scripts\seed-orders.ps1 -Count 100000        # legacy data to migrate
```

From there, follow **[DEMO.md](DEMO.md)** — the phase-by-phase script with the
exact commands, what to say at each step, and what the audience should be
watching. **[SCRIPTS.md](SCRIPTS.md)** explains every script individually: what it
does, how it does it, and the line to say while it runs.

On macOS or Linux, every PowerShell script maps to a plain command in
[scripts/COMMANDS.md](scripts/COMMANDS.md).

---

## The dashboard

`http://localhost/` is a single self-contained HTML file with no build step. It
polls the running system rather than tracking state of its own, so it cannot
overstate progress.

The panel across the top is the one worth watching. It renders the live column
list of `public.orders`, read from `information_schema`. When you apply `V2`, a
`customer_id` chip appears there while every other number on the page keeps
updating. When you apply `V4`, `customer_name` turns into a struck-through
"dropped" chip. The schema of a running application changing in front of you,
without a restart, is the entire thesis in one control.

Below that: the seven phases with the next command to run, the load generator's
failure count, the dual-write and read-source switches, backfill controls with
live rate and ETA, the verification checks, and an order table where rows with a
`NULL customer_id` are flagged amber so you can watch them disappear.

---

## Layout

```
pom.xml                     parent
db-migrations/              V1-V4. The only thing allowed to change the schema.
order-service-v1/           BLUE. No Flyway dependency, no customer_id, anywhere.
order-service-v2/           GREEN. Dual-write, backfill, verification, schema introspection.
nginx/
  nginx.docker.conf         the router
  active-target.inc         one line: where production traffic goes
frontend/index.html         the console
scripts/                    demo-up, migrate, deploy-green, switch-traffic,
                            seed-orders, traffic-monitor, status, db, reset-demo
docker-compose.yml
DEMO.md                     the showcase script
```

The module split is doing real work: `order-service-v1` contains no reference to
`customer_id` in any file, so "the old version keeps working" is a property of
the code rather than a claim in a README.

---

## API

Production traffic goes through Nginx on `:80` and lands on whichever deployment
is active. `/blue/…` and `/green/…` reach a specific deployment directly, which is
how you exercise GREEN against the real database before trusting it with traffic.

**Both versions**

| | |
|---|---|
| `POST /api/orders` | create an order |
| `GET /api/orders?limit=25` | newest orders |
| `GET /api/orders/{id}` | one order |
| `GET /api/stats` | counts |
| `GET /api/version` | which deployment answered, and its uptime |

**GREEN only** — the migration controls, all of which take effect on a running
process:

| | |
|---|---|
| `GET /api/admin/schema` | the live shape of `orders` |
| `GET /api/admin/phase` | which phase the system is in, and what to do next |
| `GET/POST /api/admin/flags` | dual-write on/off, read from legacy or new |
| `POST /api/admin/backfill/start?batchSize=1000&throttleMs=25` | start the batch job |
| `GET /api/admin/backfill/status` | progress, rate, ETA |
| `POST /api/admin/backfill/stop` | stop it; it resumes where it left off |
| `GET /api/admin/verify` | the cutover gate |
| `GET /api/admin/customers` | the customers that did not exist before |

**Nginx**

| | |
|---|---|
| `GET /router/active` | which deployment is currently receiving traffic |

---

## Running without Docker

Start a PostgreSQL yourself with a `zdt_migration` database and a `zdt` user, then:

```powershell
mvn -B clean package
mvn -pl db-migrations flyway:migrate "-Dflyway.target=1"

java -jar order-service-v1\target\order-service-v1.jar     # :8081
java -jar order-service-v2\target\order-service-v2.jar     # :8082
```

Both services read `DB_URL`, `DB_USER` and `DB_PASSWORD` from the environment.
For Nginx, copy `nginx/nginx.local.conf` and `nginx/active-target.local.inc` into
your Nginx `conf` folder, set the `DASHBOARD_ROOT` placeholder to this project's
`frontend` folder, and pass `-Local` to `migrate.ps1`, `switch-traffic.ps1`,
`seed-orders.ps1` and `db.ps1`.

---

## Resetting

```powershell
.\scripts\reset-demo.ps1
```

Wipes the volume, reapplies `V1`, points Nginx back at BLUE, and restarts. Rehearse
the demo as many times as you like.

---

## What to read if you only read one file

`order-service-v2/src/main/java/com/zdt/green/order/OrderDao.java`. It builds its
INSERT column list at runtime from the current schema, which is what lets one
running process be correct before the expand, during the backfill, after the
enforce, and after the contract — without a redeploy.
