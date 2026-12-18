# Repository Guidelines

PowerSquirrel (posq) is a power management system for households and small offices. It forecasts consumption and solar yield, and it controls batteries and large loads to cut cost and CO₂ under dynamic electricity prices. See `README.md` for the feature list.

## Language decision

Clojure is the primary language (cloud, hub, ClojureScript web), and the code must stay cheap to port to Rust. Read [docs/adr/0001-clojure-as-primary-language.md](docs/adr/0001-clojure-as-primary-language.md). Its **portability rules** are binding for all new code. The ones that come up most often:

- Sync and MQTT payloads are **plain JSON**. No transit, EDN or nippy on the wire or in persisted data.
- Encodings: decimals as strings (money `["0.04765", "EUR"]`), times as ISO-8601 UTC, UUIDv7 as strings, no namespaced keywords on the wire.
- Wire schemas are written in malli but must convert to JSON Schema: no `:fn` predicates, no custom transformers, only simple `:re` patterns.
- Domain logic is pure `.cljc`, with malli function schemas on public functions and tagged maps (`:type`) for variants. IO stays at the edges.
- Domain tests are table-driven and read JSON fixture files, so another implementation can reuse them.
- Rounding (mode, when, scale) and time zone/DST behaviour are explicit and covered by fixtures.
- Keep GraalVM native-image possible: no reflection warnings, no runtime `eval` or dynamic `require`.

## Project structure

| Path | What | Language |
|---|---|---|
| `cloud/` | Cloud service: day-ahead prices (ENTSO-E, Energy-Charts), fees, geocoding, weather, sun position | Clojure |
| `base/hub/` | Base hub on the Raspberry Pi: MQTT → 15-min aggregation → SQLite, later forecasting, control and the sync API | Clojure (see note) |
| `base/connectors/sungrow_inverter/` | Sungrow inverter connector: reads the inverter over Modbus and publishes to MQTT | Rust |
| `base/deploy/`, `base/docker-compose.yml`, `base/mosquitto/` | Compose files and Mosquitto config for the hub device | — |
| `web/` | Web frontend (shadow-cljs, UIx, reitit-frontend, PrimeReact) | ClojureScript |
| `sync/` | Sync protocol spec (`README.md`) and stream definitions (`streams.json`) | JSON / docs |
| `docs/` | ADRs (`docs/adr/`), logos | — |
| `dev/` | Babashka `posq` CLI (stub) | Clojure (bb) |

Key domain concepts:

- **Sync:** streams identified by `[topic, id]`, each with exactly one authoritative owner (cloud or a hub) and a monotonically increasing `seqid`. Objects have a `data` and a `meta` part (`type`, `deleted`). Clients authenticate with Ed25519 JWTs. Read `sync/README.md` before touching anything sync-related.
- **Prices:** EPEX day-ahead spot prices per bidding zone (`de-lu`), plus national and grid-operator fees and taxes (`cloud/resources/fees.json`, `stromnetz-berlin*.json`) with time-of-day and weekday schedules.
- **Money:** BigDecimal via `dinero` in Clojure. Never use doubles for money.

## Build, test and development commands

Tool versions are in `.tool-versions` (Java, Clojure CLI, Babashka).

### Cloud (`cloud/`)
```bash
docker compose up -d          # CouchDB for dev (5984) and tests (15984)
bin/kaocha                    # run tests (POSQ_ENV=test)
bin/kaocha --focus cloud.fees-test   # run one namespace
bin/lint                      # clj-kondo
clojure -M:run                # run the service
clojure -M:repl               # nREPL on port 56565
clojure -M:cljfmt-fix && clojure -M:nsorg-fix src test   # format
```
The ENTSO-E client needs `ENTSOE_TOKEN` in the environment (see `resources/config.edn`).

### Hub (`base/hub/`)
```bash
clojure -M:test               # kaocha
clojure -M:run                # needs MQTT_HOST/PORT/USER/PASSWORD, HUB_DB_PATH
clojure -M:repl               # nREPL on port 56566
clojure -M:cljfmt-fix
clojure -T:build uber         # target/hub.jar
docker buildx build --platform linux/arm64/v8 -t posq/hub:arm64 --load .
```
Local MQTT broker: `docker compose up -d` in `base/`.

### Sungrow connector (`base/connectors/sungrow_inverter/`)
```bash
cargo build && cargo test
cargo fmt --all && cargo clippy --all-targets -- -D warnings
```

### Web (`web/`)
```bash
yarn install
yarn dev        # shadow-cljs watch, served on http://localhost:4321
yarn test       # compiles and runs node tests
yarn lint
yarn fmt
```

### Images
`.github/workflows/publish-base-images.yml` builds ARM64 images of the hub and the Sungrow connector and pushes them to GHCR on every push that touches them.

## Coding style

- Clojure: format with cljfmt (`--remove-multiple-non-indenting-spaces`), sort namespace forms with nsorg, keep clj-kondo clean. Wire systems together with Integrant and load config with aero (`resources/config.edn`, `resources/system.edn`).
- SQL: keep it in `.sql` files (HugSQL queries, Migratus migrations) and write keywords in lower case. Follow the SQLite storage conventions in `base/hub/README.md`: integer epoch seconds, integer cents plus a currency column, basis points, and unit suffixes such as `_s`, `_w`, `_wh`.
- Rust (connectors only): 4-space indent, `cargo fmt`, `cargo clippy -D warnings`.

## Testing

- Test deterministic logic (prices, fee schedules, DST transitions, aggregation, sync rules) without network access. Use fixtures under `cloud/test/fixtures/` and fake HTTP with `clj-http-fake`.
- New domain tests: put cases in JSON fixture files and keep the Clojure test a thin loop over them (see the ADR).
- CouchDB-backed tests need the test CouchDB from `cloud/docker-compose.yml`.

## Commits and pull requests

- Commits: short, imperative, present tense ("Extract prices to function", "Add weather"), scoped to one change.
- PRs: a short description and the rationale. Add steps to reproduce or sample output where useful.
- Before review, the tests, the linter and the formatter check must pass for every component you touched.

## Security and configuration

- Never commit credentials or tokens (`ENTSOE_TOKEN`, MQTT passwords, inverter tokens). Use environment variables or untracked local files. Treat `config.json` files in connectors as local only and commit only `config.example.json`.
- External APIs: respect rate limits and send a descriptive User-Agent. Nominatim's usage policy requires one; see `cloud.geocode`.
- Only Ed25519 is accepted for JWTs. Reject every other algorithm.
