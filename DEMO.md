# How to showcase this project

This is the script. It covers the seven phases in order, and for each one it
gives you the exact command, what to say while it runs, and — most importantly —
what the audience should be looking at to know it worked.

The whole thing runs in about 20 minutes. There is a 10-minute cut at the bottom.

**The one sentence to open with:** *"I'm going to change the schema of this
database and swap the application version underneath it, and this counter of
failed requests is going to stay at zero the entire time."*

Everything after that is just keeping that promise.

---

## Before anyone is watching

Rehearse once. `reset-demo.ps1` puts you back to the starting position, so you
can run the whole thing twice and it costs you nothing.

```powershell
.\scripts\reset-demo.ps1        # only if you have run it before
.\scripts\demo-up.ps1
```

The first `demo-up.ps1` builds images and takes a few minutes. **Do that before
the demo starts**, not while people watch a Maven download.

### Four windows, arranged like this

```
┌──────────────────────────────┬──────────────────────────────┐
│  BROWSER  http://localhost/  │  Terminal 2: traffic monitor │
│  the dashboard               │  node scripts\               │
│  (biggest, front and centre) │    traffic-monitor.js        │
│                              ├──────────────────────────────┤
│                              │  Terminal 1: you type here   │
└──────────────────────────────┴──────────────────────────────┘
```

Terminal 3 is optional: `.\scripts\status.ps1 -Watch` if you would rather narrate
from text than from the browser. Keep the browser primary — the schema strip is
the thing people remember.

### Start the witness, then load the data

```powershell
# Terminal 2 - leave this running for the entire demo. Never restart it.
node scripts\traffic-monitor.js --rps 10

# Terminal 1
.\scripts\seed-orders.ps1 -Count 100000
```

No Node? `.\scripts\load-generator.ps1` does the same job.

The monitor is the only thing in the demo whose number matters. Everything else
is context. Say this out loud once, at the start:

> "This process is sending ten requests a second at the application — two-thirds
> of them writes. It counts failures. It has already started, and I'm not going
> to touch it again until the end. If anything I do drops a single request, you
> will see it here."

Then check the starting position:

```powershell
.\scripts\db.ps1 -Shape
```

`orders` has `customer_name` and no `customer_id`. `flyway_schema_history` has
exactly one row. That is a normal application on day one.

---

## Phase 00 — the problem

**Say:** *"100,000 orders, and every single one stores the customer's name as
free text. Same customer, spelled three different ways."*

```powershell
.\scripts\db.ps1 -Query "select customer_name, count(*) from orders group by 1 order by 2 desc limit 8"
```

Then the punchline query:

```powershell
.\scripts\db.ps1 -Query "select count(*) as rows, count(distinct customer_name) as spellings, count(distinct lower(customer_name)) as actual_customers from orders"
```

There are more distinct spellings than there are customers, because the seed data
deliberately contains `Ayush Sharma`, `ayush sharma` and `AYUSH SHARMA`. That is
what real production data looks like, and it is why the backfill has to normalise
rather than just copy.

**Say:** *"We need `customer_id` pointing at a real `customers` table. The
textbook answer is a maintenance window: take the app down, run the ALTER, deploy
the new code, bring it back up. That's twenty minutes of downtime and no way back
if the deploy is bad. We're not doing that."*

---

## Phase 01 — Expand: change the database under a running application

This is the first moment that earns attention. Point at the browser first, then
run the command.

```powershell
.\scripts\migrate.ps1 -Target 2
```

**What it does:** `ALTER TABLE orders ADD COLUMN customer_id BIGINT;` plus two
indexes. Nothing else.

**What the audience sees:** a `customer_id` chip appears in the schema strip at
the top of the dashboard, highlighted blue. The order table keeps refreshing. The
failure count on the monitor is still 0. **The page never reloaded and BLUE was
never restarted.**

**Say:** *"That column now exists in a database that a running application is
querying on every request — and the application didn't notice. It didn't notice
because version 1 was written before that column existed, so it never names it.
Adding a nullable column is invisible to code that doesn't mention it. That's the
whole trick of the expand step: additive changes are safe against old code."*

Then the sentence that separates this project from a CRUD app:

> **"Flyway changed the database. It did not change the application. Those are
> two different commands, and that is the only reason two versions of this app
> can share one database."**

Prove the app is untouched:

```powershell
Invoke-RestMethod http://localhost:8081/api/version
```

`uptimeSeconds` has been climbing since before the migration. If someone doubts
you, this is the number to show them.

---

## Phase 02 — Deploy GREEN *next to* BLUE

```powershell
.\scripts\deploy-green.ps1
```

The script prints BLUE's uptime before and after, on purpose:

```
BLUE uptime went 214s -> 231s
It never restarted, and it is still the deployment taking traffic.
```

**Say:** *"I did not stop 8081 to start 8082. Both are running right now, against
the same database. Version 1 knows about `customer_name`. Version 2 knows about
both columns. Same rows, two different opinions about what those rows mean —
that's the state that makes zero-downtime possible, and it's the state most
people never let themselves be in."*

**Where the traffic is:** still 100% BLUE. Nginx has not been touched. GREEN is
deployed but nobody is using it. That distinction — deployed versus released —
is worth naming explicitly.

Show that GREEN works before trusting it:

```powershell
Invoke-RestMethod http://localhost:8082/api/version
Invoke-RestMethod http://localhost:8082/api/admin/schema
```

The dashboard now shows GREEN as up in the traffic panel, still with 0% of
traffic, and the write-path panel appears: **dual write ON**, **reads from
LEGACY**.

---

## Phase 03 — Dual-write is on before anything moves

GREEN starts with dual-write already on, so there is nothing to switch — which is
the correct default, and worth explaining rather than skipping. Prove it works by
hitting GREEN **directly** (traffic is still on BLUE; this is a test, not the
cutover):

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/orders `
  -ContentType application/json `
  -Body '{"customerName":"Ayush Sharma","amount":499.00,"status":"NEW"}'
```

The response comes back with **both** `customerName` and `customerId` populated.

```powershell
.\scripts\db.ps1 -Query "select id, customer_name, customer_id from orders order by id desc limit 3"
```

**Say:** *"One INSERT, one transaction, both columns. Not a write plus a
reconciliation job — those need a catch-up process and they drift. If the
transaction commits, both representations are correct. If it rolls back, neither
exists."*

Now the question that fixes the ordering of everything that follows:

> *"Why must dual-write be on before I move any traffic? Because the very next
> thing I'm going to do is point production at GREEN — before backfilling a single
> old row. The instant I do that, every new order flows through GREEN. If GREEN
> weren't already writing `customer_id`, I'd just be manufacturing fresh NULLs
> faster than any backfill could clear them, and the migration would never
> converge. Dual-write closes the front door before I start sweeping the floor."*

Point at the dashboard: the order GREEN just wrote has a `customer_id`; the
100,000 legacy rows are still flagged amber. **That amber is what the backfill is
for — but not yet. First the traffic moves.**

---

## Phase 04 — Cut traffic to GREEN (the write cutover)

This is the move most people get backwards: the traffic switch comes **before**
the backfill, not after.

```powershell
.\scripts\switch-traffic.ps1 -To green
```

It confirms GREEN is safe to serve — up, dual-writing, and reporting its read
source — then rewrites one line of Nginx config, validates it with `nginx -t`,
and reloads. It does **not** wait for the backfill, and that is the point.

**What the audience sees:** the traffic panel flips from BLUE to GREEN mid-flight.
The monitor's `byDeployment` breakdown shows requests attributed to both — first
`blue-v1`, then `green-v2` — with **no gap between them and no failures**. The
dashboard logs the switch with a timestamp.

**Say:** *"That was `nginx -s reload`, not `restart`. Reload keeps the listening
socket open and starts new workers; the old workers finish the requests they're
already holding and then exit. Nothing is refused, nothing in flight is cut off.
If I had run `docker compose restart nginx`, that socket would close and you would
have just watched the failure count move."*

Then the sentence that makes the ordering click:

> *"Notice what I did NOT wait for: the backfill. It hasn't started. Cutting over
> now is safe because GREEN still **reads** the old `customer_name` column — which
> every row already has — and **writes** both columns. So from this second on,
> every new order is born already migrated, and the pile of un-migrated rows can
> only shrink. If I'd backfilled first with traffic still on BLUE, BLUE would keep
> minting rows with no `customer_id` and I'd be chasing a number that never
> reaches zero."*

Now the discipline point most demos skip:

```powershell
Invoke-RestMethod http://localhost:8081/api/version
```

**BLUE is still running.** *"I did not kill version 1. It's warm, it's connected
to the same database, and its data is still valid because `customer_name` is still
being written. It is my rollback path, and it stays alive until I've had a full
traffic cycle on GREEN — hours, or overnight. Deleting the old version the moment
the new one is live is how a bad deploy becomes an incident."*

### Prove the rollback works

Don't just claim it. Roll back, in front of them:

```powershell
.\scripts\switch-traffic.ps1 -To blue
```

Traffic returns to BLUE. Failures: still 0. Now go forward again:

```powershell
.\scripts\switch-traffic.ps1 -To green
```

**Say:** *"Rollback in about a second, with no data loss, because both versions
are still correct against this schema at the same time — GREEN reads the old
column, dual-write keeps BLUE's view valid. That property is the entire product of
the expand-contract pattern. Everything else is bookkeeping."*

---

## Phase 05 — Backfill in batches

Now — and only now, with new writes safely flowing through GREEN — clean up the
old rows. Click **Start backfill** on the dashboard, or:

```powershell
Invoke-RestMethod -Method Post -Uri "http://localhost:8082/api/admin/backfill/start?batchSize=1000&throttleMs=25"
```

**What the audience sees:** the coverage bar climbs, the amber rows in the order
table turn normal in waves, `customers` grows from 0 to about 40, and the monitor
keeps ticking with 0 failures. The dashboard polls faster while backfilling so
the movement is visible.

While it runs, explain what it is *not* doing:

> *"This is not `findAll()` and save. A million rows in one transaction is one
> enormous lock, one enormous WAL write, and one failure that loses everything.
> This walks the table 1,000 rows at a time, commits each batch on its own, and
> selects `where customer_id is null and id > ?` — so it's resumable and it's
> idempotent. If it dies at 60%, I restart it and it picks up at 60%."*

Also point out `throttleMs`: *"25 milliseconds between batches. On a real database
this is the difference between a migration and an outage — you are sharing that
disk with live traffic."*

### Stop it partway — this proves two things at once

Around halfway, hit **Stop**:

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/backfill/stop
.\scripts\db.ps1 -Progress
```

It stops with a few thousand rows still un-migrated. **This is the best 60 seconds
of the demo**, because a half-finished backfill lets you show both guarantees at
once.

**First, the gate says no.** Try to switch GREEN's reads to the new column right
now, while rows are still blank — on the dashboard click **read source →
customers**, or:

```powershell
try {
    Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/flags `
      -ContentType application/json -Body '{"readSource":"NEW"}'
} catch {
    $_.ErrorDetails.Message      # the 409 body: what failed, and how to fix it
}
```

It **refuses** with a 409 and tells you exactly why. On the dashboard the toggle
snaps back and a red line appears in the event log.

**Say:** *"I asked GREEN to start reading names from the new `customers` table, and
it said no. Not a crash — a refusal. Forty thousand orders still have no
`customer_id`, so reading the new column would resolve them to a blank customer.
That's silent wrongness, worse than an error, because nobody gets paged for a
blank field. This is the switch the verification gate actually protects — not the
traffic move I already made, which was always safe."*

**Second, it resumes.** Restart the backfill:

```powershell
Invoke-RestMethod -Method Post -Uri "http://localhost:8082/api/admin/backfill/start?batchSize=1000&throttleMs=25"
```

It resumes from where it stopped instead of starting over, and no row is
double-written. **Say:** *"That's what makes it safe to run against production at
4pm instead of at 2am. It can be interrupted — by me, by a deploy, by a crash —
and it just picks up."*

Let it run to completion: `remaining` reaches 0.

---

## Phase 06 — Verify, then read from the new column (the read cutover)

The backfill job says it's done. Don't trust the job — verify against the database:

```powershell
Invoke-RestMethod http://localhost:8082/api/admin/verify | ConvertTo-Json -Depth 4
```

Walk through what it actually checks, because "verification passed" means nothing
if you can't say what was verified:

- every order has a `customer_id` — counted in SQL, not from the job's own counters
- no `customer_id` points at a customer that doesn't exist
- the old and new representations agree for every row (`orders.customer_name` matches `customers.name`)
- the FK and index state matches what the current phase expects

**Say:** *"The number that matters is `remaining`. If this said Total 100,000,
Migrated 99,980, Remaining 20 — I would not flip the reads. Twenty rows is not a
rounding error, it's twenty customers who'd see a blank name. And notice this
counts in the database. If I trusted the backfill's own counter, I'd be asking the
process whether the process worked."*

Only when the dashboard verdict reads **SAFE TO CUT OVER** with every gating check
green do you make the switch — the same one that refused during the backfill:

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/flags `
  -ContentType application/json -Body '{"readSource":"NEW"}'
```

Or flip **read source → customers** on the dashboard. This time it goes through.

**Say:** *"The exact switch that refused two minutes ago now succeeds — because
the gate is satisfied, not because I forced it. GREEN is now reading customer
names from the normalised `customers` table. Nothing taking traffic reads the old
text column any more."*

Prove the read path actually changed:

```powershell
Invoke-RestMethod "http://localhost/api/orders?limit=3"
```

The names still come back correctly — but they now come from `customers.name` via
the foreign key, not from `orders.customer_name`. **That is the read cutover.**
BLUE is still alive as a rollback target, because `customer_name` is still being
written; it stops being one only when you deliberately retire it, next.

---

## Phase 07 — Contract: retire the old column

Only now, and in this order. Say each precondition as you satisfy it.

**1. Stop BLUE.** Nothing may read `customer_name` after this point — and nothing
does: traffic has been on GREEN since Phase 04, and GREEN now reads the new column.

```powershell
docker compose stop blue
```

**Say:** *"This is the moment I give up my rollback path, on purpose, because
GREEN has been serving every request for a while and I trust it. Retiring BLUE is
a decision, not an accident."*

**2. Enforce the new shape** — validate the FK, make `customer_id NOT NULL`, and
drop `NOT NULL` from `customer_name`:

```powershell
.\scripts\migrate.ps1 -Target 3
```

**Say:** *"That last part matters more than it looks. Until `customer_name` stops
being NOT NULL, I cannot turn dual-write off — the very next INSERT would fail on
a missing required column. The migration that unlocks the next step is part of
that step."*

Worth a sentence for a senior audience: *"The FK goes on as `NOT VALID` and gets
validated separately, so it never takes an ACCESS EXCLUSIVE lock while it scans
100,000 rows. And `SET NOT NULL` is preceded by a validated CHECK constraint,
which lets Postgres 12+ skip the table scan entirely. On a big table, doing this
naively is a multi-minute lock — which is downtime by another name."*

The dashboard schema strip now shows `customer_name` in amber: present, nullable,
doomed.

**3. Turn dual-write off** — stop writing the legacy column:

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/flags `
  -ContentType application/json -Body '{"dualWriteEnabled":false}'
```

No restart. GREEN's write path changes on a live process. New orders now write
`customer_id` only; reads have been coming from `customers` since Phase 06.

```powershell
.\scripts\db.ps1 -Query "select id, customer_name, customer_id from orders order by id desc limit 3"
```

The newest rows have a NULL `customer_name`. **Say:** *"Nothing reads that column
any more, and now nothing writes it either. It's just dead weight — and dead
weight in a schema is a trap for the next person."*

**4. Drop it.**

```powershell
.\scripts\migrate.ps1 -Target 4
```

The script makes you type `DROP` after listing the preconditions, because it is
the one irreversible step in the demo.

**What the audience sees:** in the schema strip, `customer_name` becomes a
struck-through dashed "dropped" chip. The application serving traffic *right now*
has a different table shape than it did 20 minutes ago and has never been
restarted. The failure count is still 0.

```powershell
.\scripts\db.ps1 -Shape
```

`orders(id, customer_id, amount, status, created_at)` — the target schema, with a
validated FK, reached with zero downtime.

---

## The close

Go to Terminal 2 and press **Ctrl+C**. The monitor prints its report:

```
=====================  ZERO-DOWNTIME REPORT  =====================
  duration            1274s
  requests sent       12684
  succeeded           12684
  failed              0
  orders created      8456
  availability        100.000%
  total outage        0ms across 0 window(s)
  latency p50 / p95   7ms / 24ms
  served by           {"blue-v1":6201,"green-v2":6483}
  status codes        {"200":4228,"201":8456}
  traffic switches
     blue-v1 -> green-v2 at request 4100
     green-v2 -> blue-v1 at request 4600
     blue-v1 -> green-v2 at request 5100
==================================================================
```

**Say:** *"Four schema versions, two application versions, one cutover, one
rollback, one cutover again, a column added and a column dropped — and the client
never saw a single failed request. That's the difference between a migration and
a maintenance window."*

Then, if you want the last word to land:

> *"None of this needed a distributed system or a new database. Postgres, Flyway,
> two jars, and one line of Nginx config. What it needed was ordering: expand,
> deploy, dual-write, **cut traffic, then backfill**, verify, read from the new
> column, contract. The step people invert is those two in bold — they backfill
> first and cut traffic last, then wonder why the un-migrated count never reaches
> zero. Do it in this order and you get neither downtime nor data loss. That
> ordering is the actual engineering."*

---

## If something goes wrong on stage

**GREEN won't start.** Check `docker compose logs green`. Almost always the
expand migration hasn't been applied yet — run `.\scripts\migrate.ps1 -Target 2`.
Nothing is broken; BLUE is still serving.

**`switch-traffic.ps1` refuses to move traffic.** It only does that for two
reasons now: GREEN isn't reachable on `:8082`, or dual-write is off on GREEN
(which would strand BLUE as a rollback target). Both are real problems worth
fixing, not things to push past. `-Force` overrides it — you need that only in the
contract phase, once BLUE is retired on purpose.

**The read-source flip refuses with a 409.** That is the verification gate doing
its job — some orders still have no `customer_id`, so reading the new column would
show blank customers. Finish the backfill until `verify` reports `safeToCutOver`,
then flip. This *is* the refusal you show on purpose in Phase 05.

**The dashboard shows a panel as unavailable.** It probes both services every
cycle; the panel returns on its own within a few seconds. It never blocks — a
missing panel means a service isn't up yet, not that the demo is stuck.

**The failure count is not 0.** Don't hide it — read it. `recentFailures` in the
monitor tells you exactly what happened, and explaining a real failure honestly
is a better answer than a clean run you can't account for. The usual causes are
`docker compose restart nginx` instead of `reload`, or stopping BLUE while
traffic is still pointed at it.

**You're short on time mid-demo.** Skip the rollback proof in Phase 04. In Phase
05 you can skip narrating the batching, but still **stop the backfill once** —
that single stop is what lets you show both the resume and the read-flip refusal,
and the refusal is the most convincing thing in the demo. Never skip that.

---

## The 10-minute version

Setup done in advance, seed already loaded, monitor already running.

1. `.\scripts\db.ps1 -Shape` — no `customer_id`. (30s)
2. `.\scripts\migrate.ps1 -Target 2` — the column appears under a running app, failures still 0. (90s)
3. `.\scripts\deploy-green.ps1` — BLUE's uptime keeps climbing; two versions, one database. (90s)
4. `.\scripts\switch-traffic.ps1 -To green` — cut traffic over **before** backfilling; monitor stays 0; BLUE stays alive as the rollback path. (90s)
5. Start the backfill; explain batching. Stop partway, try **read source → customers** → watch it refuse; resume and let it finish. (2.5m)
6. Verify, then flip **read source → customers** for real — the same switch now succeeds. (1m)
7. Stop BLUE → `-Target 3` → dual-write off → `-Target 4`. `customer_name` disappears from the strip. (2m)
8. Ctrl+C the monitor. `failed: 0`. (30s)

---

## Questions you will get, and short answers

**"What if the backfill and a live write hit the same row?"** They can't produce a
conflict. The backfill only touches rows `where customer_id is null`; dual-write
sets `customer_id` at insert time, so a live row is never a backfill candidate.
Customer creation uses `INSERT ... ON CONFLICT DO NOTHING` rather than catching a
unique violation — in Postgres a caught constraint violation marks the whole
transaction rollback-only, so "catch and retry" quietly fails.

**"Why not just use one app and feature-flag it?"** You can, and dual-write here
*is* a feature flag. But flags can't give you the instant rollback of a
still-running previous version, and they can't protect you from a bad deploy of
the new code itself. Blue/green covers the deploy; flags cover the write path.
You want both.

**"What breaks this at ten million rows?"** Nothing structural — the backfill is
already batched and keyset-paginated, so you tune `batchSize` and `throttleMs`
and it takes hours instead of minutes. What changes is that `VALIDATE CONSTRAINT`
and the index builds get long enough to need `CREATE INDEX CONCURRENTLY`, and
you'd want the backfill running as a separate worker rather than inside the API
process.

**"Would you really run migrations by hand in production?"** No — a CI job runs
the same Flyway command with the same `-target`. The point isn't that a human
types it; it's that it's a *separate step from deploying the jar*, with its own
approval. Migrating on application startup is what forces one version at a time,
and one version at a time is what forces downtime.

**"Where's the AWS version of this?"** Same shape: RDS instead of the Postgres
container, two ECS services or two target groups instead of two containers, and
an ALB weighted listener rule instead of the Nginx include file. Flyway runs as a
one-off ECS task. The pattern doesn't change — only what holds the one line of
routing config.
