# Raw commands

The PowerShell scripts in this folder are convenience wrappers with safety
checks. Everything they do reduces to the commands below, which work in any
shell — bash, zsh, cmd, or PowerShell. Use these if you are on macOS or Linux,
or if you want to show the audience that nothing is hidden.

Run all of them from the project root.

## Start the stack

```
docker compose up -d --build
```

Brings up Postgres, runs Flyway to V1 once, starts BLUE v1 on `:8081`, starts
Nginx on `:80`. GREEN is behind a Compose profile and does **not** start here.

Check it:

```
curl http://localhost:8081/api/version
curl http://localhost/router/active
curl http://localhost/api/orders?limit=5
```

## Seed legacy data

```
docker compose exec -T postgres psql -U zdt -d zdt_migration -v count=100000 \
  -f - < scripts/seed-orders.sql
```

## Migrate the schema

Each version is a separate, deliberate command. Nothing migrates on app startup.

```
# see what is applied and what is pending
docker compose run --rm flyway \
  -url=jdbc:postgresql://postgres:5432/zdt_migration -user=zdt -password=zdt_secret info

# V2 expand: add nullable orders.customer_id
docker compose run --rm flyway \
  -url=jdbc:postgresql://postgres:5432/zdt_migration -user=zdt -password=zdt_secret \
  -target=2 migrate

# V3 enforce: validate FK, customer_id NOT NULL, customer_name becomes nullable
docker compose run --rm flyway ... -target=3 migrate

# V4 contract: drop orders.customer_name
docker compose run --rm flyway ... -target=4 migrate
```

Without Docker, using the Maven plugin against a Postgres you started yourself:

```
mvn -pl db-migrations flyway:info
mvn -pl db-migrations flyway:migrate -Dflyway.target=2
```

## Deploy GREEN alongside BLUE

```
docker compose --profile green up -d --build green
```

BLUE is not touched. Compare uptimes before and after:

```
curl http://localhost:8081/api/version
curl http://localhost:8082/api/version
```

## Drive traffic (leave running)

```
node scripts/traffic-monitor.js
node scripts/traffic-monitor.js --rps 25
curl http://localhost:9000/stats
```

## Switch traffic to GREEN — before the backfill

Cutting traffic to GREEN is safe *before* any backfill: GREEN still reads the
legacy `customer_name` (every row has it) and writes both columns, so from this
moment on every new order gets a `customer_id`. That is what makes dual-write
meaningful. The cutover is one line of Nginx config plus a reload.

```
# 1. edit nginx/active-target.inc so it reads:
#      set $active_target "green:8082";

# 2. validate before applying
docker compose exec nginx nginx -t

# 3. graceful reload - drains in-flight requests, never closes the socket
docker compose exec nginx nginx -s reload

# 4. confirm
curl http://localhost/router/active
curl http://localhost/api/version
```

Roll back by putting `blue:8081` back and reloading again. BLUE stays a valid
rollback target because dual-write keeps `customer_name` populated. Do **not** use
`docker compose restart nginx` — that closes the listening socket and drops
connections, which is exactly what this project is trying to avoid.

## Backfill

With traffic already on GREEN, clean up the rows written before the expand.

```
curl -X POST "http://localhost:8082/api/admin/backfill/start?batchSize=1000&throttleMs=25"
curl http://localhost:8082/api/admin/backfill/status
curl -X POST http://localhost:8082/api/admin/backfill/stop
```

## Verify, then flip reads to the new column

Verification gates the *read* switch, not the traffic switch — traffic moved to
GREEN before the backfill. Flip reads only once `safeToCutOver` is `true`.

```
# 1. check the gate
curl http://localhost:8082/api/admin/verify        # look at safeToCutOver

# 2. when it is true, cut reads over to customers.name
curl -X POST http://localhost:8082/api/admin/flags \
  -H "Content-Type: application/json" -d '{"readSource":"NEW"}'
```

GREEN refuses this flip with a 409 while any order still lacks a `customer_id`.

## Contract

In this order, and only after reads have moved to the new column:

```
# 1. stop BLUE - nothing should read customer_name after this
docker compose stop blue

# 2. enforce the new shape (V3): validate FK, customer_id NOT NULL,
#    customer_name becomes nullable so dual-write can stop
docker compose run --rm flyway ... -target=3 migrate

# 3. turn dual-write off on GREEN (V3 must be applied first)
curl -X POST http://localhost:8082/api/admin/flags \
  -H "Content-Type: application/json" -d '{"dualWriteEnabled":false}'

# 4. now the column is genuinely unused - drop it
docker compose run --rm flyway ... -target=4 migrate
```

## Runtime flags on GREEN

```
curl http://localhost:8082/api/admin/flags

curl -X POST http://localhost:8082/api/admin/flags \
  -H "Content-Type: application/json" -d '{"readSource":"NEW"}'

curl -X POST http://localhost:8082/api/admin/flags \
  -H "Content-Type: application/json" -d '{"dualWriteEnabled":false}'
```

## Inspect the database

```
docker compose exec -it postgres psql -U zdt -d zdt_migration

# in psql:
\d orders
select count(*), count(customer_id) from orders;
select version, description, success from flyway_schema_history order by installed_rank;
select conname, convalidated, pg_get_constraintdef(oid)
  from pg_constraint where conrelid = 'public.orders'::regclass;
```

## Logs

```
docker compose logs -f blue
docker compose logs -f green
docker compose logs -f nginx     # shows which deployment served each request
```

## Reset

```
docker compose --profile green down -v
# put nginx/active-target.inc back to blue:8081
docker compose up -d --build
```

## Build without Docker

```
mvn -B clean package
java -jar order-service-v1/target/order-service-v1.jar          # :8081
java -jar order-service-v2/target/order-service-v2.jar          # :8082
```

Both read `DB_URL`, `DB_USER`, `DB_PASSWORD` from the environment and default to
`jdbc:postgresql://localhost:5432/zdt_migration` with user `zdt`.
