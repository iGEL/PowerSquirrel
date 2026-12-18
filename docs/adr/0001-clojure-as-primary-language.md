# ADR 0001: Clojure as the primary language, kept portable to Rust

* Status: Accepted
* Date: 2026-12-18

## Context

PowerSquirrel has four main parts: the cloud, the base hub and the base connectors on a Raspberry Pi or similar hardware, and the frontends. Device connectors run next to the hub. When this ADR was written the code base was still small and used two languages:

* Cloud: Clojure (about 800 lines plus tests)
* Base hub: Rust on `main`. A Clojure rewrite is on `worktree-hub-clojure-rewrite`, and the deploy compose file already assumes it.
* Base Sungrow inverter connector: Rust, a separate process that publishes to MQTT
* Web: ClojureScript (shadow-cljs, UIx), still a stub

PowerSquirrel will be open source and could become a secondary income stream. Possible models are a Home Assistant-style model (OSS plus paid cloud) and white-label sales to local German energy providers. Things that matter:

* Development speed. I have limited time, demand from the market is there and other solutions are developing.
* How much effort it takes me to review code. AI writes more and more of it, so humans mostly review and design.
* Memory and CPU use on low-end hardware, such as a Home Assistant add-on or a utility's gateway.
* How many outside contributors could take part.
* Sharing logic such as the sync protocol and price calculation across hub, cloud and frontends.
* The ecosystem for forecasting solar yield and consumption. Models are trained in Python either way; trained models can be exported to ONNX and run from any language.

### Options considered

1. **Everything in Rust.** Small static binaries, a compiler that checks AI-written code, a larger contributor pool, and one core crate usable natively, in WASM, from Python and on mobile. On the other hand: I'm much less fluent in Rust, so writing and above all reviewing code takes longer, and takes a higher mental tax.
2. **Everything in Clojure.** I have 10 years of professional Clojure, so development and review are fastest. `.cljc` shares code between JVM and JS. On the other hand: the JVM uses a lot of memory on small hardware (GraalVM native-image may help), and the contributor pool is small. Base connectors like the Sungrow inverter connector stay unaffected
3. **Keep the split.** Two languages, a little code in each, and no shared core. This is the worst of both.

## Decision

Use **Clojure** for the cloud, the hub and the web frontend (ClojureScript). Shared domain logic goes into `.cljc`.

The Sungrow connector stays in Rust. It talks to the hub only through MQTT, so the hub's language doesn't affect it. New connectors may be written in any language as long as they keep to the documented MQTT contract.

A later port to Rust, or to another language, stays an explicit option. The code must be written so that such a port is cheap. The rules in the next section are part of this decision.

## Portability rules

The cost of an AI-assisted port lies mostly in proving that the new version behaves the same, not in translating the code. These rules keep that proof cheap.

1. **Contracts outside the process are language-neutral.**
   * Sync payloads (`/fetch-objects`, `/upsert-objects`, inboxes) and MQTT payloads are plain JSON, with no transit, EDN or nippy. Transit may be used inside the web app, never on the sync protocol.
   * Encodings are defined once: decimals as strings (money as `["0.04765", "EUR"]`), times as ISO-8601 UTC, UUIDv7 as canonical strings, and no namespaced keywords on the wire.
   * Nothing on customer devices or in the cloud is stored as EDN or nippy. Use SQLite or Postgres tables, JSON, or ONNX for models.
   * Config that users edit is environment variables or JSON/TOML. aero EDN is fine for internal defaults.
   * SQL stays in `.sql` files (HugSQL, Migratus) and follows the storage conventions in `base/hub/README.md`.
2. **Wire schemas are written in malli and exported to JSON Schema.**
   * Wire schemas must convert to JSON Schema: no `:fn` predicates or custom transformers, and only simple `:re` patterns without lookarounds or backreferences.
   * The exported JSON Schema is committed, for example under `sync/schema/`.
   * CI checks that the export loses no rules: valid and invalid fixtures must get the same result from malli and from the exported JSON Schema.
3. **Tests are data.** Domain logic (prices, fees, DST handling, aggregation, sync rules) is tested with table-driven tests that read JSON input and expected output from fixture files. Another implementation must be able to run the same files. The sync HTTP API gets a black-box test suite that runs against any implementation.
4. **Pure core, IO at the edges.** Domain logic is made of pure functions in `.cljc` namespaces, with malli function schemas on public functions and closed map schemas for entities. Variants are tagged maps that dispatch on `:type`. Domain logic avoids macros that hide control flow, dynamic vars, lazy sequences with side effects, and `nil` meaning several different things.
5. **Number and time behaviour is written down.** Rounding mode, when rounding happens, and scale are specified for money. Time zones and DST handling are specified for fee schedules. Every rule is covered by fixtures, not only by code.
6. **GraalVM native-image stays possible.** Turn on `*warn-on-reflection*` and fix the warnings. No runtime `eval` or dynamic `require` in production code. This is the first answer to JVM memory problems, before considering a port.
7. **Namespaces are organised like future crates:** `core` (shared `.cljc`), `sync`, `hub`, `cloud`, `connectors`. Separate processes stay separate, so any port can go one service at a time.

## Consequences

Positive:

* Development and review are as fast as possible for me.
* One language family covers cloud, hub and web, and `.cljc` shares code without a WASM step.
* Contracts, fixtures and schemas are language-neutral. They help other clients now (the Rust connector, Home Assistant integrations, partner APIs) and a port later.

Negative:

* The hub needs a JVM: roughly 150–300 MB RAM and slow startup on a Pi. That is acceptable on a Pi 4/5 but may be a problem on small gateways.
* Fewer potential contributors.
* The rules above take some discipline and CI work, such as the JSON Schema export check and fixture-driven tests.

## Revisit when

* A white-label or hardware partner needs a device with little RAM, and GraalVM native-image doesn't solve it.
* Home Assistant add-on users regularly complain about memory use or startup time.
* Contributors are clearly put off by Clojure, or a co-maintainer who prefers Rust joins.
* My time or the review workflow changes so much that Clojure's review advantage no longer matters.
* I have the time to invest into learn Rust or another language.

## Follow-ups

* Merge `worktree-hub-clojure-rewrite` and remove the Rust hub sources from `main`.
* Add `sync/schema.cljc`, with JSON Schema export and the fixture equivalence check in CI.
* Move the expected values in `cloud/test/cloud/fees_test.clj` and `electricity_price_test.clj` into JSON fixture files.
* Document MQTT topics and payloads, starting with the Sungrow connector.
