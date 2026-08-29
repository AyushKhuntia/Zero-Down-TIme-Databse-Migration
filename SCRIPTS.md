# Every script, explained well enough to present

One page per script: where you run it, what it does, **how** it does it, and the
sentence to say out loud. The "how" section is the part that makes you sound like
you built it rather than downloaded it.

All of them live in `scripts\`. Run them from the project folder — each one finds
the project root itself, so `.\scripts\name.ps1` always works from there.

**Before the demo, once per machine**, in case PowerShell blocks unsigned scripts:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```

That lasts only for that window, so it changes nothing permanently on the machine.

---

## The cheat sheet

| # | Script | When | In one line |
|---|---|---|---|
| 1 | `demo-up.ps1` | before the audience arrives | Starts Postgres + V1 + BLUE + Nginx. GREEN deliberately absent. |
| 2 | `traffic-monitor.js` | first thing on screen | The witness. Sends 10 req/s and counts failures. |
| — | `load-generator.ps1` | only if Node is missing | Same job, pure PowerShell, no `:9000` feed. |
| 3 | `seed-orders.ps1` | before phase 01 | 100,000 legacy orders with messy names. |
| 4 | `migrate.ps1 -Target N` | phases 01, 07 | Applies exactly one schema version, on command. |
| 5 | `deploy-green.ps1` | phase 02 | Starts v2 next to a running v1 and proves v1 never restarted. |
| 6 | `switch-traffic.ps1 -To green\|blue` | phase 04 (+ rollback) | The write cutover. Confirms GREEN is safe to serve, validates, reloads Nginx. |
| 7 | `status.ps1` | any time | The whole migration state in one screen of text. |
| 8 | `db.ps1` | any time | Look in the database yourself. Trust nothing. |
| 9 | `reset-demo.ps1` | between rehearsals | Wipes everything back to the starting position. |

---

## 1. `demo-up.ps1` — build the starting position

```powershell
.\scripts\demo-up.ps1
.\scripts\demo-up.ps1 -Rebuild      # force a from-scratch image build
```

**Run it:** in your main terminal, several minutes *before* anyone is watching.
The first run compiles both Maven modules and pulls images.

**What it does.** Brings up four things: PostgreSQL, a one-shot Flyway container
that applies **only V1**, BLUE v1 on `:8081`, and Nginx on `:80`. Then it waits
until BLUE actually answers, prints which target Nginx is routing to, prints the
current schema, and tells you the next three commands.

**How it does it.** `docker compose up -d --build`. The interesting part is
`docker-compose.yml`, not the script: BLUE `depends_on` the Flyway container with
`condition: service_completed_successfully`, so the app cannot start until the
baseline migration has finished — no race on first boot. GREEN sits behind a
Compose **profile** (`profiles: ["green"]`), which is why a plain
`docker compose up` starts everything *except* GREEN. Then the script polls
`http://localhost:8081/api/version` every 3 seconds for up to 3 minutes rather
than guessing at a `sleep`, and dumps the schema by querying
`information_schema.columns` and `flyway_schema_history` directly through `psql`.

**Say:** *"This is a normal application on day one. One database, one version of
the app, schema at V1, `orders` has a `customer_name` column and nothing else.
Note there is no second version running — deploying that later, while this one is
serving, is one of the things I'm going to show you."*

**If it fails:** almost always Docker Desktop isn't running — the script checks
that first and tells you. If BLUE never answers it prints `docker compose logs
blue` output for you.

---

## 2. `traffic-monitor.js` — the witness

```powershell
node scripts\traffic-monitor.js
node scripts\traffic-monitor.js --rps 20 --host localhost --port 80
```

**Run it:** Terminal 2, visible on screen the whole time. Start it **before** you
touch anything else and never restart it. Ctrl+C at the very end prints the report.

**What it does.** Fires ~10 requests a second at `http://localhost/api` — two out
of every three are `POST /api/orders` (real writes), one is a read. It counts
sent, succeeded, **failed**, latency percentiles, which deployment served each
request, how long any outage lasted, and it notices when traffic moves from one
deployment to the other. It also serves those counters as JSON on
`http://localhost:9000/stats`, which is where the dashboard's traffic panel gets
its numbers.

**How it does it.** Zero dependencies — plain Node `http` module, no npm install,
so it starts instantly on any machine with Node. Each response body carries a
`servedBy` field (`blue-v1` or `green-v2`) that the app fills in from its own
config, so attribution comes from the server, not from a guess about which port
answered. When `servedBy` changes between two consecutive requests, that's a
traffic switch and it logs it with the request number. Failure tracking is
deliberately harsh: any non-2xx, any timeout, any socket error counts, and it
tracks *consecutive* failures so it can measure outage duration in milliseconds
rather than just counting errors.

**Say:** *"This is my client. Ten requests a second, mostly writes, going through
the load balancer exactly the way a real user would. It counts every failure. I'm
starting it now, before I change anything, and I won't touch it again until the
end. If any single thing I do today drops one request, this number moves and you
will all see it."*

**Why it matters more than anything else here:** every claim in the demo reduces
to this one counter. Without it, "zero downtime" is a slogan. With it, it's a
measurement.

### `load-generator.ps1` — the fallback

```powershell
.\scripts\load-generator.ps1 -Rps 20 -DurationSeconds 600
```

Use this only if `node -v` fails on the machine. Same traffic pattern, same final
report, `Invoke-RestMethod` in a loop instead of Node. The one thing you lose is
the `:9000` feed, so the dashboard's traffic panel stays empty and you narrate
from the terminal instead.

---

## 3. `seed-orders.ps1` — give the migration something real to do

```powershell
.\scripts\seed-orders.ps1                   # 100,000 orders
.\scripts\seed-orders.ps1 -Count 1000000    # if you want a longer backfill
```

**Run it:** main terminal, right after `demo-up.ps1`. Takes a few seconds.

**What it does.** Inserts 100,000 orders that look like legacy data: customer name
as free text, no `customer_id`, random amounts and statuses, and **deliberately
inconsistent casing** — `Ayush Sharma`, `ayush sharma` and `AYUSH SHARMA` are all
in there. Then it prints how many orders exist, how many distinct spellings, and
how many rows are in `customers` (zero).

**How it does it.** One SQL statement, not 100,000 round trips:
`generate_series(1, :count)` cross-joined against an array of ~40 names, so
Postgres generates the whole set server-side in one insert. The count is passed in
as a psql variable (`-v count=…`), and the script pipes `seed-orders.sql` into the
container's `psql` on stdin so nothing has to be copied into the image.

**Say:** *"100,000 orders, and every one stores the customer's name as free text.
Same customer spelled three different ways, because that's what production data
actually looks like. There are more distinct spellings here than there are real
customers — which is why the migration can't just copy the column, it has to
normalise it."*

**Note for yourself:** seed **before** you apply V3. After V3, `customer_id` is
`NOT NULL` and the seed would be rejected. The script catches that error and tells
you to reset.

---

## 4. `migrate.ps1` — change the database, one version at a time

```powershell
.\scripts\migrate.ps1 -Info        # what's applied, what's pending
.\scripts\migrate.ps1 -Target 2    # EXPAND: add nullable customer_id
.\scripts\migrate.ps1 -Target 3    # ENFORCE: FK + NOT NULL, free customer_name
.\scripts\migrate.ps1 -Target 4    # CONTRACT: drop customer_name
```

**Run it:** main terminal. `-Target 2` is phase 01; `-Target 3` and `-Target 4`
are phase 07 at the very end.

**What it does.** Applies migrations up to exactly the version you name and stops.
Then it re-prints `orders`' column list and the Flyway history so the change is
visible immediately, and reminds you to go look at the failure counter and the
dashboard.

**How it does it.** `docker compose run --rm flyway … -target=$Target migrate`. Two
details worth knowing:

- **`-target=N` is the whole trick.** Flyway would happily apply V1 through V4 in
  one go. Pinning the target is what lets each phase be a separate, deliberate,
  narratable step.
- **This is a separate container from the applications.** Neither app has a Flyway
  dependency and neither has a `spring.flyway` section; `ddl-auto` is `none`. The
  schema is owned by one thing that runs on command.

`-Target 4` refuses to proceed until you type `DROP`, after listing its four
preconditions — it's the one irreversible step in the demo.

**Say (this is the most important sentence in the whole presentation):**
*"Flyway just changed the database. It did not change the application. Those are
two different commands — and that separation is the only reason two versions of
this app can run against one database at the same time. If migrations ran at
application startup, you'd be forced to have exactly one version live, and one
version live is what forces downtime."*

**And for `-Target 2` specifically:** *"That column now exists in a database a
running application is querying on every single request — and the application
didn't notice, because version 1 was written before that column existed so it
never names it. Additive changes are invisible to old code. That's the entire
safety argument for the expand step."*

**And for `-Target 3`:** *"Look at the last line of that migration — it drops
`NOT NULL` from `customer_name`. Until that happens I cannot turn dual-write off,
because the next INSERT would fail on a missing required column. The migration
that unlocks the next step is part of that step. Also notice the foreign key went
on as `NOT VALID` and got validated separately, so it never took an exclusive
lock while scanning 100,000 rows — doing that naively is a multi-minute lock,
which is downtime under a different name."*

---

## 5. `deploy-green.ps1` — two versions, one database

```powershell
.\scripts\deploy-green.ps1
```

**Run it:** main terminal, phase 02, right after `-Target 2`.

**What it does.** Builds and starts GREEN v2 on `:8082`. Prints GREEN's flags
(dual-write ON, reads from LEGACY) and the schema it can see. Then it prints
BLUE's uptime from **before** and **after** the deploy, and confirms Nginx is
still pointing at BLUE.

**How it does it.** `docker compose --profile green up -d --build green` — the
profile is why GREEN wasn't running already, and naming the service means Compose
touches nothing else. Before starting anything it records
`GET :8081/api/version → uptimeSeconds`, and reads it again afterwards; two
increasing numbers are proof that BLUE was never restarted, rather than a promise
that it wasn't. It also checks whether `orders.customer_id` exists yet and
**warns instead of blocking** — GREEN is written to cope with the un-expanded
schema, and letting it cope is worth demonstrating.

**Say:** *"I did not stop 8081 to start 8082. Look at the uptime — it went from
214 seconds to 231 seconds straight through the deploy. Both versions are running
right now, against the same database. Version 1 thinks a customer is a string.
Version 2 thinks it's a foreign key. Same rows, two different opinions about what
they mean — and that's the state that makes zero downtime possible. It's also the
state most teams never allow themselves to be in, which is exactly why they need
maintenance windows."*

**Then, the distinction people remember:** *"GREEN is **deployed**. It is not
**released**. Nginx hasn't been touched — 100% of traffic is still on BLUE. I can
test the new version against the real production database with real data before a
single user touches it."*

---

## 6. `switch-traffic.ps1` — the write cutover

```powershell
.\scripts\switch-traffic.ps1                # just report where traffic goes
.\scripts\switch-traffic.ps1 -To green      # cut over
.\scripts\switch-traffic.ps1 -To blue       # roll back
.\scripts\switch-traffic.ps1 -To green -Force   # skip the safe-to-serve gate on purpose
```

**Run it:** main terminal, phase 04 — *before* the backfill. Then `-To blue` and
back to `-To green` to demonstrate rollback. The cutover is deliberately early: it
does not wait for the backfill, and it should not.

**What it does.** Four steps, in this order:

1. **Confirms GREEN is safe to serve** — `GET :8082/api/version`. It checks GREEN
   is reachable and that **dual-write is on** (so BLUE stays a valid rollback
   target), and reports GREEN's read source. It does **not** wait for the backfill
   or for verification — moving traffic to GREEN is safe while GREEN still reads
   the legacy `customer_name` column. If GREEN is down or dual-write is off, it
   prints why and **exits without touching anything**.
2. Rewrites one line in `nginx/active-target.inc`.
3. Runs `nginx -t` to validate the config — and if it's invalid, **restores the
   previous file** and refuses to reload.
4. Runs `nginx -s reload`.

Then it reads `/router/active` and `/api/version` back to prove where traffic
actually landed, and reminds you that BLUE is still alive as the rollback path.

> **Why this isn't gated on the backfill.** The dangerous switch in this whole
> migration is *reading* the new column, not *serving* from GREEN. GREEN reads
> `customer_name` until you explicitly flip it, so it can take traffic the moment
> it's up and dual-writing — and doing so is what makes dual-write meaningful:
> every new order starts getting a `customer_id`. The verification gate therefore
> lives on the read-source flip (`POST /api/admin/flags`, Phase 06), not here.

**How it does it.** The Nginx config never changes — only a one-line include file
containing `set $active_target "blue:8081";`. A regex rewrites that one line, and
the main config does `proxy_pass http://$active_target`. Using a **variable** in
`proxy_pass` matters: it makes Nginx resolve the hostname at request time through
Docker's DNS (`resolver 127.0.0.11`), so the config loads successfully even
before the `green` container exists. Without that, Nginx would refuse to start
while GREEN was undeployed and the whole demo would be impossible.

**The single most important technical point in the project:**

> **`nginx -s reload` is not `nginx restart`.** Reload keeps the listening socket
> open. The master process reads the new config, spawns new workers with it, and
> tells the old workers to stop accepting new connections but *finish the requests
> they're already holding*. Nothing is refused, nothing in flight is cut. If you
> ran `docker compose restart nginx` instead, that socket would close for a second
> and the failure counter would move — the whole demo would be lost to a single
> wrong verb.

**The refusal that used to live here has moved.** The "watch it say no" moment is
no longer on this script — cutting traffic early is safe. The switch that refuses
while rows are un-migrated is the **read-source flip** (dashboard: read source →
customers, or `POST /api/admin/flags {"readSource":"NEW"}`): GREEN returns a 409
until `verify` reports `safeToCutOver`. Show that during the backfill in Phase 05 —
it's the most convincing refusal in the demo.

**Say, on the real cutover:** *"One line of config, validated before it was
applied, then a graceful reload. Watch the monitor: requests attributed to
`blue-v1`, then requests attributed to `green-v2`, no gap between them, zero
failures. That's the release."*

**Say, on rollback:** *"BLUE is still running. I didn't kill it. Its data is still
valid because dual-write is still filling in `customer_name`, so it's a working
rollback target — watch."* — run `-To blue`, point at the still-zero failure
count, then go forward again. *"Rollback in about a second, no data loss, because
both versions are simultaneously correct against this schema. That property is the
entire product of the expand-contract pattern. Everything else is bookkeeping."*

**`-Force` exists for one purpose:** the contract phase. Once you've stopped BLUE
and turned dual-write off on purpose, the safe-to-serve check would correctly
object that dual-write is off; `-Force` tells it you know — BLUE is gone by design.
Outside that, leave the gate on.

---

## 7. `status.ps1` — the whole migration in one screen

```powershell
.\scripts\status.ps1
.\scripts\status.ps1 -Watch      # refresh every 2 seconds
```

**Run it:** optional third terminal, if you'd rather narrate from text than from
the browser. Good for screen-share where the dashboard is hard to read.

**What it does.** Prints eight sections: which deployments are up and their
uptimes, where Nginx is routing, the live schema, the write-path flags, the data
counts, backfill progress, the traffic counters, the cutover verdict with each
gating check, and what to do next.

**How it does it.** It calls seven endpoints and formats the answers — `/router/active`
on Nginx, `/api/version` on both apps, and `/api/admin/schema`, `/api/stats`,
`/api/admin/backfill/status`, `/api/admin/verify`, `/api/admin/phase` on GREEN,
plus `:9000/stats` from the monitor. Every call is wrapped so a missing service
degrades one line instead of crashing the script — which matters, because for the
first part of the demo GREEN genuinely doesn't exist.

**Say:** *"Nothing here is stored in the tool. Every number is read live from the
running system or straight out of Postgres, so it can't tell me the migration is
further along than it really is."*

---

## 8. `db.ps1` — look in the database yourself

```powershell
.\scripts\db.ps1 -Shape                                  # columns, constraints, flyway history
.\scripts\db.ps1 -Progress                               # migration progress from SQL
.\scripts\db.ps1 -Query "select count(*) from orders"     # one statement
.\scripts\db.ps1                                          # interactive psql
```

**Run it:** any time someone doubts the dashboard. This is your answer to "how do
we know that's real?"

**What it does.** `-Shape` dumps `orders`' columns with nullability, every
constraint with whether it's **validated**, and the Flyway history table.
`-Progress` counts total / migrated / remaining / percent, how many customers were
extracted, and checks for orphaned `customer_id` values. `-Query` runs one
statement. No switches drops you into `psql`.

**How it does it.** `docker compose exec postgres psql`, with the SQL piped in on
stdin. `-Progress` is written to work at **every phase**: before V2 there is no
`customer_id` column at all, and naming it would be a hard SQL error rather than
returning zero — so the script asks `information_schema` first with psql's `\gset`
and `\if`, and prints a different query when the column doesn't exist yet. Small
thing, but it means you can hit that command at any point in the demo without
getting a red error in front of an audience.

**Say:** *"Straight out of Postgres, no application in the middle. Total 100,000,
migrated 100,000, remaining zero, orphans zero. And here's the constraint list —
notice the foreign key says `validated`, which means Postgres has actually checked
every row, not just promised to check future ones."*

---

## 9. `reset-demo.ps1` — rehearse again

```powershell
.\scripts\reset-demo.ps1
.\scripts\reset-demo.ps1 -Full     # also delete the built images
```

**Run it:** between rehearsals. Never during a demo. It asks you to type `RESET`
because it's destructive.

**What it does.** Stops everything including GREEN, deletes the database volume,
points **both** Nginx include files back at BLUE, and brings the starting position
back up. Then tells you to reseed.

**How it does it.** `docker compose --profile green down -v` — the `--profile
green` is required or the GREEN container survives the teardown, and `-v` is what
actually deletes the Postgres volume so Flyway starts from an empty history. The
step people forget is resetting the router: if you leave the include file pointing
at GREEN, your next rehearsal starts halfway through the demo with a container
that doesn't exist. It resets both the Docker and the local include files so it
doesn't matter which mode you were in.

**Say:** nothing — the audience never sees this one.

---

## The two non-PowerShell files in `scripts\`

**`seed-orders.sql`** — the actual insert. Worth opening if someone asks how you
made 100,000 rows quickly: `generate_series` cross-joined with a name array, one
statement, server-side.

**`COMMANDS.md`** — every raw `docker` / `curl` / `mvn` / `psql` command the
scripts wrap. Use this if you're presenting on macOS or Linux, or if someone asks
"but what is it actually running?" It also carries the warning in bold: do not use
`docker compose restart nginx`.

---

## The order, as one block you can keep on a sticky note

```powershell
# before the audience arrives
.\scripts\demo-up.ps1
.\scripts\seed-orders.ps1 -Count 100000

# terminal 2, and leave it alone
node scripts\traffic-monitor.js

# the demo
.\scripts\db.ps1 -Shape                  # phase 00: no customer_id
.\scripts\migrate.ps1 -Target 2          # phase 01: expand
.\scripts\deploy-green.ps1               # phase 02: two versions, one DB
                                         # phase 03: dual write (already on)
.\scripts\switch-traffic.ps1 -To green   # phase 04: cut traffic BEFORE the backfill
.\scripts\switch-traffic.ps1 -To blue    #          prove rollback
.\scripts\switch-traffic.ps1 -To green   #          and forward again
                                         # phase 05: backfill from the dashboard;
                                         #           stop partway, try read->NEW (REFUSED), resume, finish
                                         # phase 06: verify, then flip read source -> customers
docker compose stop blue                 # phase 07: contract
.\scripts\migrate.ps1 -Target 3
.\scripts\migrate.ps1 -Target 4
# Ctrl+C the monitor -> failed: 0
```

---

## Three questions you'll get about the scripts

**"Would you run migrations by hand in production?"** No — a CI job runs the same
Flyway command with the same `-target`. The point isn't that a human types it; it's
that it's a **separate step from deploying the jar**, with its own approval gate.
These scripts are that pipeline, made visible.

**"Why PowerShell and not a Makefile?"** Because the demo runs on Windows and I
wanted zero setup for anyone who clones it. Every script is a thin wrapper — the
real work is `docker compose`, `flyway`, `psql` and `nginx -s reload`, and
`COMMANDS.md` lists all of it verbatim so nothing is hidden inside a script.

**"What's the one script that's actually clever?"** `switch-traffic.ps1`, and only
because of the ordering: confirm GREEN is safe to serve, then write the one line,
then `nginx -t` to validate, then `nginx -s reload` — and it rolls the config file
back if validation fails. It can refuse before touching anything, and it can never
leave Nginx running a config that doesn't parse. The verification gate that waits
for the backfill isn't in this script — it's on the read-source flip, because
reading the new column early is the switch that's actually dangerous, not moving
traffic to a GREEN that still reads the old one.
