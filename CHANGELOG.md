# Changelog

All notable changes to `cycles-spring-ai-starter` will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.4.5] — 2026-12-30

### Security

- **Jackson 2.21.10 through client 0.3.6.** The starter now depends on `cycles-client-java-spring` 0.3.6, which moves Jackson 2 from 2.21.9 to 2.21.10. That version fixes CVE-2026-142546, CVE-2026-150521 and GHSA-268j-6pjg-73vh in `jackson-databind`, and CVE-2026-142547 in `jackson-core`. It normally reaches applications whose build does not manage Jackson. A build that enforces Spring Boot's versions keeps the Jackson version of its Spring Boot release, which is 2.21.9 or older today, so override it there:
  - With `spring-boot-starter-parent` or the `io.spring.dependency-management` plugin, set `jackson-bom.version` (Spring Boot 3.5) or `jackson-2-bom.version` (Spring Boot 4) to `2.21.10`.
  - With the `spring-boot-dependencies` BOM imported in Maven, import `com.fasterxml.jackson:jackson-bom` 2.21.10 before it.
- **On Spring Boot 4, check Jackson 3 as well.** The three CVEs also affect Jackson 3 before 3.1.10. Spring Boot 4 uses Jackson 3 itself, and 4.0.11, 4.1.4 and 4.2.1 manage 3.1.9. This starter does not bring it in, so no starter release changes it. Set `jackson-bom.version` to `3.1.10`, or import `tools.jackson:jackson-bom` 3.1.10 before the Spring Boot BOM.

### Changed

- `aspectjweaver`, which also comes with the client, is 1.9.27 instead of 1.9.25.1 where the application does not manage it.

No API, configuration or behaviour change in the starter.

## [0.4.4] — 2026-12-29

### Fixed

- **Spring AI's own trace values are kept.** `CyclesChatClientObservationConvention` replaced the high-cardinality values that Spring AI puts on chat traces by default: advisor names, conversation ID and tool names. They were missing whenever the Cycles convention was in use, also with `cycles.spring-ai.emit-reservation-id-on-trace=false`. The convention now adds `cycles.reservation_id` to them.
- **After upgrading,** chat traces carry these values again whenever Spring AI supplies them. If your tracing backend charges by unique tag values, or conversation IDs must not appear there, filter them with a Micrometer `ObservationFilter`.

### Documentation

- **The `SubjectResolver` example works with a normal API key.** It set the tenant from the login name, but the Cycles server returns `403 FORBIDDEN` when the tenant differs from the API key's tenant. The README and Javadoc now keep the tenant and set the workspace.

## [0.4.3] — 2026-12-29

### Fixed

- **Starts on Spring Boot 4 with any model provider.** The starter now depends on `cycles-client-java-spring` 0.3.5, which declares the Jackson 2 library it uses. Spring Boot 4 brings in Jackson 3 instead, so with 0.4.2 an application started only if another library, such as Spring AI's OpenAI module, happened to bring in Jackson 2. With Spring AI's Ollama module it failed at startup with `ClassNotFoundException: com.fasterxml.jackson.core.type.TypeReference`.

No starter behaviour or configuration changed, and applications on Spring Boot 3.5 behave as before.

### Documentation

- **Cycles tags are on chat traces by default.** The README said to attach `CyclesChatClientObservationConvention` with a builder method that Spring AI does not have. Spring AI attaches the bean by itself, so traces from the auto-configured `ChatClient.Builder` carry the Cycles tags, including the tenant and the reservation ID. The README now says so and shows how to turn them off.

### Internal

- CI runs the compiled classes on Spring Boot 3.5 with Spring AI 1.0 and 1.1, and on Spring Boot 4.0, 4.1 and 4.2 with Spring AI 2.x. The README lists the supported pairs.
- The demo application moves to Spring Boot 4.2.1. It could not start since its move to Spring AI 2.x, which needs Spring Boot 4. CI only compiled it; it now also runs the demo's startup test.

## [0.4.2] — 2026-12-09

### Fixed

- **A reserve 409 with an unreadable body is a denial.** The starter now depends on `cycles-client-java-spring` 0.3.4, which keeps the HTTP status of an error response whose body cannot be decoded as JSON (a proxy's HTML page, a truncated body) and sets error code `UNKNOWN` (`RESERVATION_EXPIRED` for a 410). Such a 409 now throws `CyclesBudgetDeniedException` with reason code `UNKNOWN` in both `fail-open` modes; with 0.4.1 it was a transport error, so `fail-open=true` ran the call unbudgeted. On commit, an unreadable 410 recovers through the `POST /v1/events` fallback, and other unreadable non-2xx commit responses, including 401 and 403, are retried durably rather than released; because `UNKNOWN` is a retryable code, they log the transient-failure warning, not the authentication error.
- Client 0.3.4 also sends `overage_policy=ALLOW_IF_AVAILABLE` on the expired-commit fallback event it builds for `@Cycles`; this starter has sent it on its own fallback events since 0.4.1.

## [0.4.1] — 2026-12-08

### Fixed

- **Live budget denials are now enforced.** A live reservation is denied with HTTP 409 (`BUDGET_EXCEEDED`, `BUDGET_FROZEN`, `BUDGET_CLOSED`, `OVERDRAFT_LIMIT_EXCEEDED`, `DEBT_OUTSTANDING`, `TENANT_CLOSED`), not with a 2xx `decision=DENY`, which only dry_run and decide return. 0.4.0 and earlier sent every non-2xx reserve response to the fail-open handling, so with `fail-open=true` a denied chat call, stream or tool call ran with no reservation, and with `fail-open=false` it threw `IllegalStateException` instead of `CyclesBudgetDeniedException`. Every reserve 409 that reaches the starter as a 409 now throws `CyclesBudgetDeniedException` (reason code = the server's `error`) whatever `fail-open` says, across the call advisor, stream advisor and tool callback. The exception: `IDEMPOTENCY_MISMATCH`, a client defect that keeps the HTTP-failure handling. A 409 with an unknown or missing error code is also treated as a denial, so an unrecognized conflict cannot run the call unbudgeted.
- **Expired-commit fallback event sends `overage_policy=ALLOW_IF_AVAILABLE`.** The `POST /v1/events` body built after `RESERVATION_EXPIRED` used to omit the policy, relying on the old spec default. Since cycles-protocol runtime 0.1.25.19 an omitted policy inherits the budget's or tenant's `commit_overage_policy`, so a `REJECT` setting with insufficient funds would have refused spend that already happened.
- **Behaviour change:** applications with `fail-open=true` that hit a budget limit now get `CyclesBudgetDeniedException` instead of an unbudgeted call. Applications with `fail-open=false` that caught `IllegalStateException` for denials should catch `CyclesBudgetDeniedException`, as the README always documented. `getScopePath()` is null for 409 denials because the error body does not carry the scope.
- **Known limitation:** `cycles-client-java-spring` 0.3.3 reports a 409 whose body cannot be decoded as JSON (truncated, or replaced by a proxy) as a transport error with status -1, so under `fail-open=true` that response still proceeds. The fix belongs in the client library.

## [0.4.0] — 2026-07-27

Fixes the commit-durability defect: `CyclesBudgetLifecycle.commitOrFailOpen(...)` made ONE synchronous commit attempt — under the default `fail-open=true`-style handling any failure was logged and swallowed (spend silently under-counted), under `fail-open=false` it threw `IllegalStateException` — and it never inspected error codes, so `RESERVATION_EXPIRED` (where the server has ALREADY returned the reserved budget to the pool) was dropped like any other failure. A commit records spend that already happened; dropping it is an accounting bug.

### Fixed

- **Durable commit handling.** The commit path now mirrors the fleet template in `cycles-client-java-spring` 0.3.0's `CyclesLifecycleService.handleCommit` (cycles-spring-boot-starter PR #109, python-SDK PR #89 lineage), delegating failures to the library's `retry.CommitRetryEngine` / `JournaledCommitRetryEngine` (journal-first on-disk per-identity journal with replay, exponential backoff on a daemon scheduler, `DisposableBean` flush on shutdown):
  - 2xx → success.
  - Transport failure (thrown or `transportError` response) / 5xx / 429 (including bodyless) / retryable error code → `engine.schedule(reservationId, commitBody, eventFallbackBody, retryAfterMs)` — 429's `Retry-After` is passed through. **No throw, no silent drop, in BOTH fail-open and fail-closed modes** — durability owns transient commit failures now.
  - 401/403 → error log + schedule for replay (fix credentials, restart). Never released, never thrown.
  - `RESERVATION_EXPIRED` → warn + `engine.scheduleEvent(...)`: spend recovered via `POST /v1/events` with the commit's idempotency key (exactly-once across restarts), the reservation-time subject/action, `metadata.recovered_reservation_id` + `metadata.recovery_reason=commit_after_reservation_expired`, and no `overage_policy` (spec default ALLOW_IF_AVAILABLE never rejects — right bias for spend that already happened).
  - `RESERVATION_EXPIRED` also triggers on a **raw 410 status** whose body carries no parseable error code (bodyless/mangled 410) — matching the SDK; still `scheduleEvent`, never the genuine-4xx policy (fleet decision D1).
  - `RESERVATION_FINALIZED` / `IDEMPOTENCY_MISMATCH` → warn only.
  - Other genuine 4xx rejections → the lifecycle **releases the rejected reservation itself** (best-effort, reason `commit_rejected_<code>`, matching the SDK's `CyclesLifecycleService`), THEN applies the ONLY remaining place the historical fail-open/fail-closed policy holds (fail-open: log; fail-closed: throw). This harmonizes all three commit sites: the tool callback's commit moved OUT of its invocation try/catch, so a fail-closed rejection now propagates as a commit failure instead of being caught as a "tool-call-failed" invocation failure that double-released with a misleading reason and discarded the successful tool result; the call advisor and stream advisor need no release of their own on that exception (previously the call advisor threw without releasing, and the stream advisor's commit `Mono.error` bypassed its upstream `doOnError` release). Reserve-side fail-open semantics are unchanged.
  - Any other non-2xx status outside every known class (e.g. a 3xx from a misconfigured proxy) → **warn only** — no throw, no schedule, no release (previously fell into the genuine-4xx policy and could throw under fail-closed).

### Added

- **`CommitRetryEngine` wiring.** The auto-configuration injects the SDK's auto-configured engine bean into both advisors and the tool gate, and registers a fallback `JournaledCommitRetryEngine` bean (`@ConditionalOnMissingBean`) for contexts where `CyclesAutoConfiguration` isn't active. One shared engine per app: single journal identity, single retry thread, Spring lifecycle flush on shutdown (`cycles.retry.flush-timeout`).
- **`CyclesBudgetLifecycle.ActiveReservation`** — `reserveOrFailOpen(...)` now returns this record (id + originating `ReservationCreateRequest`) instead of a bare id, threading the reservation-time subject/action to the commit site for the event fallback body. `commitOrFailOpen(ActiveReservation, ChatClientResponse)` takes it. `CyclesBudgetLifecycle` is documented internal API; the advisor/tool user-facing surface is unchanged.
- New engine-injecting constructors on `CyclesBudgetAdvisor`, `CyclesBudgetStreamAdvisor`, `CyclesToolCallback`, `CyclesToolGate`, and `CyclesBudgetLifecycle` (preferred; used by the auto-config). All previous constructors are preserved and now build a private `JournaledCommitRetryEngine` internally, so direct-instantiation callers get durability by default too.

### Behavior note

- **The preserved (now `@Deprecated`) constructors build a LIVE journaled commit-retry engine per instance.** With production-shaped `CyclesProperties` (base-url + api-key/tenant set) that engine writes an on-disk journal under the real user home (`~/.runcycles`) and performs a once-per-JVM startup replay of pending records — in downstream unit tests, a mocked `CyclesClient` could replay and discard real pending commit records. Tests must use the engine-injecting constructors with a mock `CommitRetryEngine`. The journal is deliberately NOT disabled on these constructors: durability-by-default is the point for production direct-instantiation users. Hardening in the same release: `CyclesToolGate`'s deprecated constructors now build exactly ONE engine per gate instance (previously each `wrap()` call built its own engine — one journal replay claim and retry thread per wrapped tool).

### Changed

- **Streaming commit failures no longer error the stream** except for genuine 4xx rejections in fail-closed mode — transient/auth/expired failures are scheduled on the engine and the stream completes normally (previously any fail-closed commit failure surfaced as `onError`).
- Docs: README "Commit durability" table, `fail-open` property docs (now reserve-side + genuine 4xx commit rejections only), `CyclesSpringAiProperties.failOpen` javadoc.

### Dependencies

- `io.runcycles:cycles-client-java-spring` **0.2.5 → 0.3.0** (provides `retry.CommitRetryEngine`, `retry.JournaledCommitRetryEngine`, the `journal` package, and `CyclesResponse.getRetryAfterMs()`). NOTE: 0.3.0 ships from cycles-spring-boot-starter PR #109 — until that PR merges and releases to Maven Central, this version resolves only from a local `~/.m2` install.

### Verification

`mvn -B verify` → BUILD SUCCESS, 183 tests (up from 152), jacoco bundle 97.93% instruction / 98.21% branch (gate ≥ 95%). New coverage: transient→schedule (both fail modes), 429 with/without `Retry-After`, retryable-unknown 4xx code, 401/403 replay, expired→event fallback body shape (idempotency-key reuse, recovery markers, subject/action passthrough incl. custom `SubjectResolver`), raw-410-with-unparseable-body→event fallback, FINALIZED/IDEMPOTENCY_MISMATCH warn-only, genuine-4xx `commit_rejected_<code>` release-then-policy at all three commit sites (single release, no double-release, correct reason; stream: `onError` surfaces), non-4xx unclassifiable (302) warn-only, dual-autoconfig wiring (SDK's `CyclesAutoConfiguration` + this starter's → exactly one `CommitRetryEngine`, the SDK's `retryEngine` bean), per-gate single engine on the deprecated `CyclesToolGate` constructors, engine bean wiring/override. All engine interactions in tests use a mocked `CommitRetryEngine`; contexts that build a real engine carry no `cycles.base-url` (or set `cycles.journal.enabled=false`), so the journal is disabled and never touches the real user home.

## [0.3.1] — 2026-05-12

Documentation-only patch release. No code changes. v0.3.1 == v0.3.0 functionally; cut to ship the corrected javadoc + README config-reference examples on Maven Central.

### Fixed

- **`cycles-spring-ai-starter` per-token cost examples were off by 10x.** The `CyclesSpringAiProperties` javadoc for `inputCostPerToken` / `outputCostPerToken` and the README's configuration-reference table both stated:
  - `OpenAI gpt-4o input $2.50/1M tokens = 25 USD_MICROCENTS per token`
  - `OpenAI gpt-4o output $10.00/1M tokens = 100 USD_MICROCENTS per token`
  - `Unit.java` (the canonical SDK definition) says `1 USD = 100,000,000 microcents`, so the correct values are **`250`** and **`1000`** respectively. The previous examples appear to have been written assuming `1 microcent = 1e-7 USD` rather than the actual `1e-8 USD`.
  - Impact on 0.3.0 users: anyone copying the example into their `application.yml` set `input-cost-per-token: 25` and the advisor committed token-based actuals **10x lower than the real provider cost**. Budgets blew through silently because the audit accounting under-reported by an order of magnitude.
- Updated javadoc on both properties + the YAML example in `tokenEstimatorEncoding`'s javadoc + the README config-reference table to use `250` / `1000` and to spell out the conversion (`1 USD = 100,000,000 USD_MICROCENTS`) so future readers don't have to re-derive it.
- Test comment `commitUsesComputedCostWhenRatesAndUsagePresent` previously labeled its arbitrary small rates as "OpenAI gpt-4o-style"; rewrote the comment to be explicit that the rates are arbitrary for arithmetic readability (real gpt-4o is 250 / 1000).

### Why a patch release for a docs-only change

The wrong numbers shipped inside the 0.3.0 source/javadoc jars on Maven Central. Anyone reading the javadoc from their IDE or from search.maven.org gets the wrong example. A patch release is the only way to fix that surface. Users on 0.3.0 who copied the wrong example numbers and noticed audit/budget undercounting: upgrade to 0.3.1 and bump your `input-cost-per-token` / `output-cost-per-token` values by 10x.

### Verification

`mvn -B clean verify` → BUILD SUCCESS, 152 tests, jacoco 100% / 100%. `mvn -B javadoc:jar` → zero warnings.

## [0.3.0] — 2026-05-12

Three new extension points and a trace-correlation tag. Nothing in 0.3.0 breaks v0.2.0 callers — the new behaviors are off by default or controlled by `@ConditionalOnMissingBean` beans that supplement (not replace) v0.2.0 defaults.

### Added

- **Pluggable `SubjectResolver`.** New interface `io.runcycles.client.java.springai.subject.SubjectResolver` — `Subject resolveSubject(ChatClientRequest)`. Default impl `PropertiesSubjectResolver` preserves v0.2.0 behavior (reads tenant/workspace/app from `CyclesProperties` on every call, ignores the request). Users register a custom `SubjectResolver` bean for per-call attribution (e.g. tenant from an authenticated principal); auto-config's default backs off via `@ConditionalOnMissingBean`. The request parameter is `null` on the tool-gating path; implementations should handle `null` defensively. Threaded through `CyclesBudgetAdvisor`, `CyclesBudgetStreamAdvisor`, `CyclesToolGate`, `CyclesToolCallback`, and `CyclesBudgetLifecycle` via new constructor overloads (old constructors preserved for backward compatibility).
- **Pluggable `PromptTokenEstimator`.** New interface `io.runcycles.client.java.springai.tokenizer.PromptTokenEstimator` — `long estimateTokens(ChatClientRequest)`. Default impl `CharsPerTokenEstimator` preserves v0.2.0 `chars / 4` heuristic; also exposes an explicit-ratio constructor for tuning (e.g. ratio=1 for CJK-heavy content). Optimization: the lifecycle short-circuits before invoking the estimator when `estimate-from-prompt=false` OR both cost-per-token rates are 0.
- **`JtokkitPromptTokenEstimator`** — real BPE encoding via `com.knuddels:jtokkit` (`optional=true` Maven dep). Supports `cl100k_base` (gpt-3.5-turbo, gpt-4), `o200k_base` (gpt-4o family), `p50k_base`, `p50k_edit`, `r50k_base`. Opt in via `cycles.spring-ai.token-estimator-encoding=<name>`. When the property is set but jtokkit isn't on the classpath, the auto-config logs a WARN at startup and falls back to chars/4. Unknown encoding name fails bean initialization at startup (not silently at first call).
- **`cycles.reservation_id` on chat-client observations.** When `CyclesChatClientObservationConvention` is applied, the advisor stores the active reservation_id in `request.context()` after a successful reserve, and the convention emits it as a high-cardinality KeyValue at observation-stop time. Enables trace ↔ Cycles reservation correlation in tracing backends. Disable via `cycles.spring-ai.emit-reservation-id-on-trace=false`. New internal constants class `CyclesObservationContextKeys` holds the well-known context key (`cycles.reservation_id`) so the advisor and convention agree on spelling.
- **End-to-end integration test** — `CyclesSpringAiIntegrationTest` boots a Spring context with the real auto-configuration active, a mock `CyclesClient`, and a stub `ChatModel`, and verifies the advisor attachment + reserve/call/commit lifecycle through real `chatClient.prompt(...).call()` invocations. Covers happy path, user-provided `SubjectResolver` override, observation convention availability for opt-in, and reservation_id key constant alignment.

### Configuration properties (new)

- `cycles.spring-ai.token-estimator-encoding` (string, default unset). When set + jtokkit on classpath, swaps the chars/4 default for real BPE encoding.
- `cycles.spring-ai.emit-reservation-id-on-trace` (boolean, default `true`). Operator opt-out for the high-cardinality reservation_id tag.

### Auto-configuration

Now wires seven beans (each `@ConditionalOnMissingBean` so users can override): the existing five (`CyclesBudgetAdvisor`, `CyclesBudgetStreamAdvisor`, `ChatClientCustomizer`, `CyclesToolGate`, `CyclesChatClientObservationConvention`) plus the new `SubjectResolver` (`PropertiesSubjectResolver` default) and `PromptTokenEstimator` (`CharsPerTokenEstimator` default, or `JtokkitPromptTokenEstimator` when the encoding property is set + jtokkit on classpath).

### Internal

- `CyclesBudgetLifecycle.buildSubject()` removed; delegates to the injected `SubjectResolver`. The old inline subject-building logic now lives in `PropertiesSubjectResolver`.
- `CyclesBudgetLifecycle.extractPromptCharCount()` removed; delegates to the injected `PromptTokenEstimator`. The chars/4 logic now lives in `CharsPerTokenEstimator`.
- `CyclesChatClientObservationConvention.getHighCardinalityKeyValues()` no longer calls `super` — Spring AI's default impl NPEs on insufficiently-stubbed contexts and emits nothing we currently care about. Documented in the source.
- Test bundle: 142 tests across 12 test classes (up from 93 in v0.2.0). Bundle coverage gate met (`mvn -B clean verify` passes the jacoco `check` rule with 24 missed / 1418 covered instructions, 6 missed / 132 covered branches; full breakdown in TEST_COVERAGE_GAPS.md).

### Dependencies

- `com.knuddels:jtokkit:1.1.0` added as `optional=true` Maven dependency. Consumers who opt in to the jtokkit estimator must add it explicitly to their app pom.

## [0.2.0] — 2026-05-12

All v0.1.0 "known limitations" addressed. This release lands streaming-chat gating, real `ChatResponse.Usage` extraction on commit, prompt-based per-call estimates, `ToolCallback` decoration via `CyclesToolGate`, and a chat-client `ObservationConvention` for Cycles attribution on traces. See per-feature entries below.

### Added

- **Streaming chat gating via `CyclesBudgetStreamAdvisor`.** Mirrors the `CyclesBudgetAdvisor` lifecycle for `chatClient.prompt(...).stream()` invocations. The full pipeline runs inside `Flux.defer(...)`: reservation happens **per subscription** (no leak when the Flux is assembled but never subscribed; resubscribing produces a fresh reservation). Reserve failures (denial, transport) surface as `onError` rather than synchronous throws. Commit runs inside `concatWith(Mono.defer(...))` so fail-closed commit failures surface as `onError` to the subscriber — matching the non-streaming advisor's fail-fast contract. Releases on stream error, subscriber cancellation, or `chain.nextStream` throwing during assembly.
- **Real `ChatResponse.Usage` extraction on commit** (applies to both the call and stream advisors). Reads token usage from the chat response after a successful call/completion and commits the actual cost instead of the pre-call estimate. Three modes:
  - `estimate-unit=TOKENS`: commits total tokens from `Usage.getTotalTokens()`.
  - `input-cost-per-token` and/or `output-cost-per-token` configured: commits `(promptTokens × inputRate) + (completionTokens × outputRate)`.
  - Otherwise: continues to commit the estimate as actual (v0.1.0-compatible fallback).
- **Prompt-based reservation estimate.** New `cycles.spring-ai.estimate-from-prompt` boolean property (default `false`). When enabled with `input-cost-per-token` and/or `output-cost-per-token` set, the pre-call reservation is computed from the prompt char count rather than the fixed `default-estimate`. Token approximation: `prompt-chars / 4`; reservation amount: `tokens × (inputRate + outputRate)`. Falls back to `default-estimate` when prompt text is empty, rates are 0, or the computed estimate would be 0. Applies to both the call and stream advisors.
- **Tool-level budget gating via `CyclesToolCallback`.** Wrapper class around Spring AI `ToolCallback` that reserves before each tool invocation, commits on success, releases on exception. Tool reservations commit `default-estimate` as actual — tool callbacks don't expose token usage to the gate. Action labels are reported separately from chat: `cycles.spring-ai.tool-action-kind` (default `tool.call`) and `cycles.spring-ai.tool-action-name-prefix` (default `spring-ai-tool:`, the wrapped tool's name is appended). Auto-configured `CyclesToolGate` factory bean — users opt in by calling `cyclesToolGate.wrap(myTool)` where they construct their tools.
- **`CyclesChatClientObservationConvention`** — Spring AI `ChatClientObservationConvention` that extends `DefaultChatClientObservationConvention` and appends low-cardinality Cycles attribution tags to every chat-client trace: `cycles.tenant`, `cycles.workspace`, `cycles.app`, `cycles.action_kind`, `cycles.action_name`. Auto-configured as a bean but **not auto-attached** to the ChatClient.Builder — users opt in via `builder.observationConvention(cyclesConvention)` so trace visibility remains a deliberate choice. Per-call high-cardinality identifiers (reservation IDs) are intentionally excluded; that surface can be added in a future release if there's demand for trace ↔ reservation correlation. Null SDK properties (tenant/workspace/app) are substituted as `unknown` to satisfy Micrometer's KeyValues non-null contract.

### Configuration properties (new)

- `cycles.spring-ai.input-cost-per-token` (long, default `0`). Rejected at binding time when negative.
- `cycles.spring-ai.output-cost-per-token` (long, default `0`). Rejected at binding time when negative.
- `cycles.spring-ai.estimate-from-prompt` (boolean, default `false`).
- `cycles.spring-ai.tool-action-kind` (string, default `tool.call`).
- `cycles.spring-ai.tool-action-name-prefix` (string, default `spring-ai-tool:`).

### Auto-configuration

Now wires five beans (each with `@ConditionalOnMissingBean` so users can override): `CyclesBudgetAdvisor`, `CyclesBudgetStreamAdvisor`, the `ChatClientCustomizer` (bean name `cyclesChatClientCustomizer`) that attaches both advisors, `CyclesToolGate` (tool-wrapper factory, not auto-applied), and `CyclesChatClientObservationConvention` (not auto-attached to builders).

### Internal

- Reserve / commit / release plumbing extracted to `CyclesBudgetLifecycle`, shared by the call advisor, stream advisor, and tool callback. Promoted to `public` (marked **internal API** in javadoc) so the new tool package can reuse it. The lifecycle accepts explicit action-kind / action-name labels so tool reservations are distinguishable from chat reservations in audit history.
- Build dependency: `spring-boot-dependencies` BOM imported alongside `spring-ai-bom` in `dependencyManagement` so `reactor-test` (used by the streaming tests) has a managed version.
- Test bundle: 93 tests across 6 test classes; 100% instruction / 100% branch coverage on the bundle.

## [0.1.0] — 2026-05-12

### Added
- `CyclesBudgetAdvisor` — Spring AI `CallAdvisor` that performs the reserve → call → commit/release lifecycle against the Cycles server for every `chatClient.prompt(...).call()` invocation. Pre-call denials throw `CyclesBudgetDeniedException` before the LLM is contacted. Reserves the estimate before delegating to `chain.nextCall`; commits the estimate as actual on success; releases the reservation on chain exception.
- `CyclesChatClientCustomizer` (auto-configured) — the `ChatClientCustomizer` bean that actually attaches the advisor to the auto-built `ChatClient.Builder` via `builder.defaultAdvisors(advisor)`. Exposing only the `CallAdvisor` bean is **not** sufficient in Spring AI 1.0+; the customizer is the supported wiring path.
- `CyclesBudgetDeniedException` — public exception carrying `reasonCode` and `scopePath` from the Cycles denial response so callers can branch on specific failure modes.
- `CyclesSpringAiAutoConfiguration` — gated on `ChatClient` and `ChatClientCustomizer` classes on the classpath, on a `CyclesClient` bean being present (provided by the underlying `cycles-client-java-spring` auto-configuration), and on `cycles.spring-ai.enabled` (default true).
- `CyclesSpringAiProperties` — configuration surface under `cycles.spring-ai.*`: `enabled`, `default-estimate`, `estimate-unit`, `action-kind`, `action-name`, `fail-open`.
- Demo module `cycles-spring-ai-demo` showing the wiring against the Spring AI OpenAI starter.
- Comprehensive unit test coverage of the reserve / call / commit / release matrix including malformed 2xx response handling, commit-failure-doesn't-release semantics, and release HTTP failure logging. 100% bundle instruction coverage (jacoco `check` rule ≥ 95%).

### Known limitations (all addressed in 0.2.0)
- Streaming chat (`StreamAdvisor`) was not yet covered.
- Estimate was a fixed constant (`default-estimate`); no per-call dynamic estimates.
- Commit used estimate as actual; no real `ChatResponse.Usage` token-count extraction.
- No `ToolCallback` decoration; no tool-level authority gates.
- No `ObservationConvention`; no richer audit-trail attribution.

### Dependencies
- Spring Boot 3.5.3
- Spring AI 1.0.0 (BOM-managed; verified compatible up through 1.1.6 via Dependabot bump)
- `io.runcycles:cycles-client-java-spring:0.2.2` (transitive, provides the HTTP client)
