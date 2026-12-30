# AUDIT.md — cycles-spring-ai-starter

## 2026-12-30 — Client 0.3.6: Jackson 2.21.10 (0.4.5)

**Problem.** Jackson 2.21.9 is affected by CVE-2026-142546, CVE-2026-150521 and GHSA-268j-6pjg-73vh in `jackson-databind`, and by CVE-2026-142547 in `jackson-core`. This starter does not declare Jackson; it gets it from `cycles-client-java-spring`. Client 0.3.6 (cycles-spring-boot-starter #158) moves to 2.21.10, but 0.4.4 pins client 0.3.5, so its users did not get the fix from this starter.

**Change.** The client dependency moves to 0.3.6. No starter code changes. Client 0.3.6 also moves `aspectjweaver` from 1.9.25.1 to 1.9.27.

**Who gets it.** Resolved with Maven for sample applications: without managed versions, 0.4.4 gives Jackson 2.21.9 and 0.4.5 gives 2.21.10. With `spring-boot-starter-parent` 3.5.16 or 4.2.1, Spring Boot's own version applies (2.21.4 and 2.21.9) until the application overrides it. The overrides in the changelog give 2.21.10 with the 3.5.16 and 4.2.1 parents and with the imported 4.2.1 BOM. `jackson-core` has the same version as `jackson-databind` in every case.

**Jackson 3.** The three CVEs also affect Jackson 3 before 3.1.10, and Spring Boot 4.0.11, 4.1.4 and 4.2.1 manage 3.1.9. The starter does not use or declare Jackson 3, so this is for the application to override; the changelog says how.

**Tests.** The same compiled classes pass all 210 tests on Spring Boot 3.5.16 with Spring AI 1.0.9 and 1.1.8, 4.0.11 with 2.0.4, and 4.1.4 and 4.2.1 with 2.1.1. CI runs these pairs with the Jackson version that each Spring Boot release manages. All five also pass locally with Jackson 2.21.10, and the three Spring Boot 4 pairs with Jackson 3.1.10 as well. Coverage is unchanged: 97.0% instruction, 97.2% line and 98.3% branch.

## 2026-12-29 — Keep Spring AI's own trace values; SubjectResolver examples (0.4.4)

**Problem.** `CyclesChatClientObservationConvention.getHighCardinalityKeyValues` did not call the superclass. Spring AI attaches this bean to the auto-configured `ChatClient.Builder` in place of its default convention, so chat traces lost the advisor names, conversation ID and tool names that Spring AI adds by default. This also happened with `emit-reservation-id-on-trace=false`. A code comment gave the reason: the superclass can throw when request fields are null, and its values were not needed. Spring AI always supplies those fields.

**Change.** The method returns the superclass values and appends `cycles.reservation_id` when the property is on and the call holds a reservation. With a null context, request, prompt or context map, none of which Spring AI produces, it returns no values. Traces gain up to three values after the upgrade; the changelog says how to filter them.

**Examples.** The README and the Javadoc of `SubjectResolver`, `PropertiesSubjectResolver` and the auto-configuration derived the tenant from the login. The Cycles server rejects a subject whose tenant differs from the API key's tenant with 403, and the starter uses one key. The examples now keep the tenant and set the workspace. Found by the reviews of cycles-docs #1124, which corrected the docs site.

**Tests.** The new test compares the result with `DefaultChatClientObservationConvention` for a request with an advisor, a conversation ID and a tool, with the reservation ID on and off. The same compiled classes pass all 210 tests on Spring Boot 3.5.16 with Spring AI 1.0.9 and 1.1.8, 4.0.11 with 2.0.4, and 4.1.4 and 4.2.1 with 2.1.1. Coverage is 97.0% instruction, 97.2% line and 98.3% branch.

## 2026-12-29 — Client 0.3.5: starts on Spring Boot 4 without another source of Jackson 2 (0.4.3)

**Problem.** `cycles-client-java-spring` 0.3.4 uses Jackson 2 classes without declaring the dependency. Spring Boot 4 brings in Jackson 3, so this starter failed at startup there unless another library supplied Jackson 2. Spring AI's OpenAI and Anthropic modules do; its Ollama module does not.

**Change.** The client dependency moves to 0.3.5 (cycles-spring-boot-starter #155), which declares `jackson-databind`. No starter code changes. The starter stays built on Spring Boot 3.5.16: a 4.x base would move Gradle applications on Spring Boot 3 that use a plain `platform(...)` BOM to Spring Boot 4. The cost is that Dependabot alert GHSA-qrf8-rpgm-gx6r stays open; it concerns Spring Security request matchers, which this starter does not use.

**Found on the way.** The demo could not start: it combined Spring Boot 3.5.16 with Spring AI 2.1.1, which needs Spring Boot 4, and CI only compiled it. It moves to Spring Boot 4.2.1 and CI runs its startup test. One integration test mocked `ChatModel.getOptions()`, which Spring AI 1.x does not have, so it could not run there; it now uses the existing stub class.

The README and Javadoc said the observation convention had to be applied by hand, with `ChatClient.Builder.observationConvention(...)`. No supported Spring AI version has that method, and Spring AI attaches the bean by itself, so Cycles tags, including the tenant and reservation ID, have been on traces by default. The behaviour is unchanged; the text now describes it and shows how to turn the tags off. Checked in applications on Spring Boot 3.5.16 and 4.2.1, with and without the opt-out.

**Tests.** The same compiled classes pass all 208 tests on Spring Boot 3.5.16 with Spring AI 1.0.9 and 1.1.8, 4.0.11 with 2.0.4, and 4.1.4 and 4.2.1 with 2.1.1. A new CI job runs these pairs. Outside the repository, a packaged application on each pair made a call, a stream and a denied call against a stub Cycles and OpenAI server: the first two were reserved and committed, and the denied one never reached the model. With Spring AI's Ollama module on Spring Boot 4.2.1, an application fails at startup with 0.4.2 and starts with 0.4.3.

## 2026-12-09 — Client 0.3.4: unreadable error bodies keep their status (0.4.2)

**Problem.** The 0.4.1 entry below left one gap: `cycles-client-java-spring` 0.3.3 turned an error response whose body was not JSON into a transport error with status -1, so a reserve 409 from a proxy page or a truncated body skipped `liveDenial` and, under `fail-open=true`, ran the call unbudgeted.

**Change.** The client was fixed in cycles-spring-boot-starter 0.3.4 (PR #152): such a response keeps its HTTP status, carries the stand-in body `{"error": "UNKNOWN"}` (`RESERVATION_EXPIRED` for a 410) and reports `isBodyUnreadable()`. This release bumps the dependency to 0.3.4; no starter code changes. `liveDenial` already treats any 409 except `IDEMPOTENCY_MISMATCH` as a denial, so the reason code is `UNKNOWN`. On commit, `UNKNOWN` is a retryable code, so an unreadable 409, 400 or 404 is scheduled for durable retry instead of the genuine-4xx release path, and an unreadable 410 reaches the event fallback through its `RESERVATION_EXPIRED` stand-in. An unreadable 2xx is still a transport error, as before.

**Tests.** New `CyclesBudgetLifecycleUnreadableBodyTest` runs the real `DefaultCyclesClient` against `MockWebServer`: an HTML 409 and a truncated-JSON 409 on reserve throw `CyclesBudgetDeniedException` under `fail-open=true`; an HTML 500 on reserve keeps fail-open handling; an HTML 410 on commit schedules the event fallback with no release; an HTML 409 on commit schedules a retry with no release. 208 tests pass; instruction coverage 97.0%, line coverage 97.2%. Version 0.4.2.

## 2026-12-08 — Enforce live 409 budget denials (0.4.1)

**Problem.** `CyclesBudgetLifecycle.reserveOrFailOpen` recognised a denial only as a 2xx body with `decision=DENY`. Per cycles-protocol-v0 ERROR SEMANTICS a live reservation is denied with HTTP 409 and `error` = `BUDGET_EXCEEDED`, `BUDGET_FROZEN`, `BUDGET_CLOSED`, `OVERDRAFT_LIMIT_EXCEEDED`, `DEBT_OUTSTANDING` or `TENANT_CLOSED`; 2xx `DENY` comes only from dry_run and decide. Every 409 therefore went to `handleReserveHttpFailure`: under `fail-open=true` the model or tool call ran with no reservation (an enforcement bypass), under `fail-open=false` it threw `IllegalStateException` instead of the documented `CyclesBudgetDeniedException`. The existing tests mocked only the 2xx `DENY` shape. Found by the docs-vs-implementation review (finding C2).

**Change.** Before the HTTP-failure handling, a reserve response with status 409 becomes `CyclesBudgetDeniedException` with the server's `error` as the reason code, in both fail-open modes. All three entry points (call advisor, stream advisor, tool callback) go through `reserveOrFailOpen`, so one change covers them. `IDEMPOTENCY_MISMATCH` keeps the HTTP-failure handling: it means the client reused an idempotency key with a different body, not that the budget said no. A 409 with an unknown or missing error code is a denial too: a denied attempt must not proceed without a reservation, and letting an unrecognized code fall to fail-open would reopen the bypass for any future denial code. (Some denials, such as `OVERDRAFT_LIMIT_EXCEEDED`, can clear later; the application may retry.) The scope path is null for 409 denials; `ErrorResponse` carries no scope.

**Tests.** `CyclesBudgetAdvisorTest`: each of the six denial codes in both fail-open modes throws `CyclesBudgetDeniedException` with that reason code and never calls the model, commits or releases (12 cases); a bodyless 409 is a denial under fail-open; `IDEMPOTENCY_MISMATCH` throws `IllegalStateException` fail-closed and proceeds fail-open; a 404 keeps fail-open handling. `CyclesBudgetStreamAdvisorTest`: a 409 `BUDGET_FROZEN` under fail-open surfaces as `onError` without engaging the chain. `CyclesToolCallbackTest`: a 409 `DEBT_OUTSTANDING` under fail-open throws and never invokes the tool. 202 tests pass, coverage gates (95%) met. An unknown 409 code (`ACTION_QUOTA_EXCEEDED`) is a denial and keeps the code verbatim. Version 0.4.1.

**Also fixed.** `buildEventFallbackBody` (the `POST /v1/events` body this starter builds after `RESERVATION_EXPIRED` and hands to the retry engine) omitted `overage_policy`, relying on the old spec default. Since cycles-protocol runtime 0.1.25.19 an omitted policy inherits the budget's or tenant's policy, so a `REJECT` setting with insufficient funds could refuse spend that already happened. The body now sends `ALLOW_IF_AVAILABLE`; `CyclesBudgetLifecycleDurableCommitTest` asserts it.

**Not changed here.** `cycles-client-java-spring` 0.3.3 decodes an error body as JSON before recording the status (`DefaultCyclesClient.exchangeAndMap`). A 409 whose body is not JSON (a proxy's HTML page, a truncated body) therefore arrives as a transport error with status -1, and the starter cannot tell it was a conflict: fail-open proceeds, fail-closed throws `IllegalStateException`. This can happen with a proxy that substitutes its own page or with a response truncated after the headers arrive. The README and CHANGELOG state the limitation; the fix belongs in the client library, which should keep the status when the body does not decode.

## 2026-12-06 — Dependabot dependency review

PRs #129 and #130 align the demo and starter on Maven Flatten Plugin 1.10.0 for POM generation.

## 2026-11-25 - Dependabot dependency review

PRs #123 and #126 align the demo and starter on the Spring AI 2.1.0 BOM. CI verifies and installs the starter on Java 21, then compiles the demo against it. PR #122 pins the Scorecard action to the upstream v2.6.0 commit.

## 2026-11-22 — Dependabot dependency review

PR #120 updated `actions/setup-java` in the publishing workflow. The `d1374f8` pin matches upstream v6.3.0, and the workflow continues to select Temurin JDK 21.

## 2026-11-11 - Dependabot dependency review

Combines PRs #118 and #115 (flatten-maven-plugin 1.9.0 in the starter and demo), #114 (setup-java 6.2.0), and #116 (CodeQL SARIF uploader 4.39.3). Action pins match upstream releases. The flatten plugin fixes CI-friendly property interpolation and now requires Maven 3.9+; README documents that build requirement. resolveCiFriendliesOnly, updatePomFile, revision handling, and Java 21 remain unchanged. Starter verify/install and demo compilation must pass together.

Includes current main. Application source and authoritative YAML contracts are unchanged. Existing test, coverage (at least 95% lines), conformance, and security gates remain enabled and must pass before merge.

## 2026-10-23 — Publishing and workflow dependency maintenance

Consolidates Dependabot PRs #104, #105, and #106: Central publishing Maven plugin
0.12.0, setup-java 6.1.0, and CodeQL SARIF uploader 4.39.0. Action pins were
verified against upstream release tags. Plugin 0.12.0 fixes Maven 3.10
staging metadata and adds opt-in skipUpload; existing publishing settings
are preserved. Reference: https://central.sonatype.org/publish/publish-portal-maven/

No runtime dependencies, public APIs, or YAML protocol contracts change.
Existing Java 21 build, tests, coverage, and applicable recovery-conformance
gates must pass on the consolidated commit before merge. Coverage thresholds
remain unchanged. Publishing-profile validation does not upload artifacts.


## 2026-10-14 — Dependency maintenance

Consolidates Dependabot PRs #103, #99, and #101: SHA-pinned CodeQL SARIF uploader 4.38.3 and Scorecard 2.5.0, plus Netty BOM 4.2.19.Final in the demo. The starter already uses the same Netty release on main; the demo override now agrees. Netty release notes include HTTP parser and resource-consumption security fixes. Existing starter tests, coverage gates, and demo compilation must pass on the combined commit before merge. Protocol definitions and application source are unchanged.

This file tracks **protocol-surface** and **public-API** changes. Per the project rule (see [CLAUDE.md](./CLAUDE.md)): update this file whenever the public Java API, configuration property surface, or auto-configuration behavior changes.

## Dependency compatibility — 2026-08-26

- Upgraded the starter and demo from Spring AI 1.1.7 to 2.0.1 while retaining
  Spring Boot 3.5.16 and Java 21 compatibility.
- Updated the `ChatModel` integration-test fixture to return the non-null default
  `ChatOptions` expected by Spring AI 2 request construction. Production model
  behavior and the Cycles advisor implementation are unchanged.
- No Cycles protocol, public Java API, configuration property, advisor ordering,
  or auto-configuration behavior changed.

## What "protocol surface" means here

The Spring AI starter does not own its own protocol — it delegates to the Cycles runtime via the existing client surface in [cycles-spring-boot-starter](https://github.com/runcycles/cycles-spring-boot-starter) (and through it, the [cycles-protocol](https://github.com/runcycles/cycles-protocol) YAML spec). Changes recorded here are limited to:

- Public Java types under `io.runcycles.client.java.springai.*`
- `@ConfigurationProperties` keys (`cycles.spring-ai.*`)
- Auto-configuration ordering / conditions
- Advisor `@Order` values and the contract they imply

## Public surface (v0.1.0)

| Component | FQCN | Stability |
|---|---|---|
| Auto-configuration | `io.runcycles.client.java.springai.autoconfigure.CyclesSpringAiAutoConfiguration` | API stable |
| Configuration properties | `io.runcycles.client.java.springai.autoconfigure.CyclesSpringAiProperties` (prefix: `cycles.spring-ai`) | API stable |
| Budget advisor (non-streaming) | `io.runcycles.client.java.springai.advisor.CyclesBudgetAdvisor` | API stable |
| Denial exception | `io.runcycles.client.java.springai.CyclesBudgetDeniedException` | API stable |

## Public surface added in 0.2.0-SNAPSHOT

| Component | FQCN | Notes |
|---|---|---|
| Budget advisor (streaming) | `io.runcycles.client.java.springai.advisor.CyclesBudgetStreamAdvisor` | Mirrors the call advisor's lifecycle for `ChatClient.stream()` invocations. Reserves before subscribing; commits on `ON_COMPLETE` using usage from the last chunk; releases on error or cancel |
| Lifecycle helper (internal API) | `io.runcycles.client.java.springai.advisor.CyclesBudgetLifecycle` | Promoted to `public` from package-private so the new tool package can reuse the reserve / commit / release plumbing. Marked **internal API** in javadoc — surface may change between minor releases |
| Tool callback decorator | `io.runcycles.client.java.springai.tool.CyclesToolCallback` | Spring AI `ToolCallback` wrapper that reserves / commits / releases per tool invocation. Reports `tool.call` / `spring-ai-tool:<name>` action labels (configurable). Commits `default-estimate` as actual (no usage data from tools) |
| Tool gate factory | `io.runcycles.client.java.springai.tool.CyclesToolGate` | Auto-configured factory: users call `cyclesToolGate.wrap(myTool)` to opt in to per-tool gating. Not auto-applied to tools |
| Observation convention | `io.runcycles.client.java.springai.observation.CyclesChatClientObservationConvention` | Extends Spring AI's `DefaultChatClientObservationConvention` to append low-cardinality `cycles.*` attribution tags to chat-client traces. Auto-configured as a bean, which Spring AI attaches to the auto-configured `ChatClient.Builder` |

## Public surface added in 0.3.0-SNAPSHOT

| Component | FQCN | Notes |
|---|---|---|
| Subject resolver | `io.runcycles.client.java.springai.subject.SubjectResolver` | Functional interface: `Subject resolveSubject(ChatClientRequest)`. Auto-configured default backs off via `@ConditionalOnMissingBean` — users register their own bean for per-request subject routing (e.g. tenant from auth principal). The request parameter is `null` on the tool-gating path; implementations must handle `null` |
| Default subject resolver | `io.runcycles.client.java.springai.subject.PropertiesSubjectResolver` | Default impl. Reads tenant/workspace/app/workflow/agent/toolset from `CyclesProperties` on every call (preserves v0.2.0 behavior). Ignores the request parameter |
| Prompt token estimator | `io.runcycles.client.java.springai.tokenizer.PromptTokenEstimator` | Functional interface: `long estimateTokens(ChatClientRequest)`. Auto-configured default backs off via `@ConditionalOnMissingBean`. Used by the lifecycle for prompt-based reservation sizing when `estimate-from-prompt=true` |
| Default token estimator | `io.runcycles.client.java.springai.tokenizer.CharsPerTokenEstimator` | Default impl. Preserves v0.2.0 `chars / 4` heuristic. Constructor variant accepts an explicit ratio for tuning (e.g. ratio=1 for CJK content) |
| jtokkit token estimator | `io.runcycles.client.java.springai.tokenizer.JtokkitPromptTokenEstimator` | Real BPE encoding via `com.knuddels:jtokkit:1.1.0` (`optional=true` Maven dep). Supports `cl100k_base`, `o200k_base`, `p50k_base`, `p50k_edit`, `r50k_base`. Auto-configured when `cycles.spring-ai.token-estimator-encoding` is set + jtokkit on classpath |
| Observation context keys | `io.runcycles.client.java.springai.observation.CyclesObservationContextKeys` | Internal constants — well-known keys used to thread Cycles state through `ChatClientRequest.context()` for the observation convention to read. Only `RESERVATION_ID = "cycles.reservation_id"` currently |

## Public surface added in 0.4.0

| Component | FQCN | Notes |
|---|---|---|
| Commit retry engine bean | `io.runcycles.client.java.spring.retry.CommitRetryEngine` (from the SDK) | Fallback `@Bean @ConditionalOnMissingBean` registration of `JournaledCommitRetryEngine` in `CyclesSpringAiAutoConfiguration` — the SDK's own engine bean wins when `CyclesAutoConfiguration` is active. Injected into both advisors and the tool gate via new engine-accepting constructors (old constructors preserved; they build a private engine). Spring lifecycle handles the `DisposableBean` flush |
| Active reservation holder (internal API) | `io.runcycles.client.java.springai.advisor.CyclesBudgetLifecycle.ActiveReservation` | Record (id + originating `ReservationCreateRequest`). `reserveOrFailOpen(...)` returns it (was `String`); `commitOrFailOpen(...)` takes it — threads reservation-time subject/action to the commit site for the `POST /v1/events` fallback body. Internal-API change only |

## Property keys (v0.1.0)

| Key | Type | Default | Notes |
|---|---|---|---|
| `cycles.spring-ai.enabled` | boolean | `true` | Master switch; when `false`, no auto-configured beans register. |
| `cycles.spring-ai.default-estimate` | long | `1000` | Default per-call reservation estimate. Used unless `estimate-from-prompt=true` derives one per call. |
| `cycles.spring-ai.estimate-unit` | string | `USD_MICROCENTS` | Cycles `Unit` enum name. Falls back to `USD_MICROCENTS` if unrecognized. |
| `cycles.spring-ai.action-kind` | string | `llm.chat` | Action.kind label reported to Cycles for chat invocations. |
| `cycles.spring-ai.action-name` | string | `spring-ai-chat` | Action.name label reported to Cycles for chat invocations. |
| `cycles.spring-ai.fail-open` | boolean | `false` | When `true`, transport / unexpected errors are logged and the call proceeds. Budget denials (`DENY` decision) are always surfaced regardless. |

## Property keys added in 0.2.0-SNAPSHOT

| Key | Type | Default | Notes |
|---|---|---|---|
| `cycles.spring-ai.input-cost-per-token` | long | `0` | Per-input-token cost in the configured estimate unit. When > 0 (or `output-cost-per-token` > 0), enables real-token-based actual accounting at commit time. Rejected as `IllegalArgumentException` at binding when negative. |
| `cycles.spring-ai.output-cost-per-token` | long | `0` | Per-output-token cost in the configured estimate unit. Same validation as the input rate. |
| `cycles.spring-ai.estimate-from-prompt` | boolean | `false` | When `true` and `input-cost-per-token` and/or `output-cost-per-token` is > 0, pre-call reservation is sized from prompt char count (`chars / 4` token approximation × combined rate). Falls back to `default-estimate` when prompt is empty or rates are zero. |
| `cycles.spring-ai.tool-action-kind` | string | `tool.call` | Action.kind label reported to Cycles for `CyclesToolCallback`-wrapped tool invocations (distinct from chat's `action-kind`). |
| `cycles.spring-ai.tool-action-name-prefix` | string | `spring-ai-tool:` | Prefix prepended to the wrapped tool's name to produce the action.name label (e.g. `spring-ai-tool:get_weather`). |

## Property keys added in 0.3.0-SNAPSHOT

| Key | Type | Default | Notes |
|---|---|---|---|
| `cycles.spring-ai.token-estimator-encoding` | string | _unset_ | When non-null/non-blank AND jtokkit is on the classpath, the auto-config registers `JtokkitPromptTokenEstimator` with this encoding instead of `CharsPerTokenEstimator`. Valid values (case-insensitive): `cl100k_base`, `o200k_base`, `p50k_base`, `p50k_edit`, `r50k_base`. Unknown values fail bean initialization at app startup (not silently at first call). When property set but jtokkit absent, the auto-config logs a WARN and falls back to chars/4. |
| `cycles.spring-ai.emit-reservation-id-on-trace` | boolean | `true` | When `true`, the `CyclesChatClientObservationConvention` emits the active `cycles.reservation_id` as a high-cardinality KeyValue on chat-client observations. Default is `true`. Set to `false` to omit when tracing backend charges by unique tag-value combinations. |

## Auto-configuration conditions

`CyclesSpringAiAutoConfiguration` activates when ALL of:

1. `org.springframework.ai.chat.client.ChatClient` is on the classpath.
2. `org.springframework.ai.chat.client.ChatClientCustomizer` is on the classpath.
3. A `CyclesClient` bean is registered (provided by `cycles-client-java-spring`'s `CyclesAutoConfiguration`).
4. `cycles.spring-ai.enabled=true` (default).

When active, it registers (each with `@ConditionalOnMissingBean` semantics so users can override):

- `SubjectResolver` — default impl `PropertiesSubjectResolver` reads subject defaults from `CyclesProperties` on every call. Override with a custom bean for per-request attribution. **Added in 0.3.0-SNAPSHOT.**
- `PromptTokenEstimator` — default impl `CharsPerTokenEstimator` (chars/4 heuristic), OR `JtokkitPromptTokenEstimator` when `cycles.spring-ai.token-estimator-encoding` is set + jtokkit on the classpath. Override with a custom bean for provider-specific tokenizers. **Added in 0.3.0-SNAPSHOT.**
- `CyclesBudgetAdvisor` — the non-streaming chat advisor.
- `CyclesBudgetStreamAdvisor` — the streaming chat advisor.
- A name-conditional `ChatClientCustomizer` (bean name `cyclesChatClientCustomizer`) that attaches both advisors via `builder.defaultAdvisors(callAdvisor, streamAdvisor)`. Name-keyed so it doesn't back off in the presence of unrelated `ChatClientCustomizer` beans (memory, RAG, etc.).
- `CyclesToolGate` — the tool-wrapper factory (not auto-applied to tools).
- `CyclesChatClientObservationConvention` — the observation convention bean (Spring AI attaches it to the auto-configured `ChatClient.Builder`). As of 0.3.0-SNAPSHOT also emits `cycles.reservation_id` as a high-cardinality KeyValue when applied (controlled by `cycles.spring-ai.emit-reservation-id-on-trace`).
- `CommitRetryEngine` — fallback `JournaledCommitRetryEngine` registration; backs off to the SDK's own engine bean when `CyclesAutoConfiguration` is active. **Added in 0.4.0.**

If any condition fails, none of the above register.

## Advisor order

Both `CyclesBudgetAdvisor.getOrder()` and `CyclesBudgetStreamAdvisor.getOrder()` return `Ordered.HIGHEST_PRECEDENCE + 100`. Documented intent: run early enough that budget denial precedes any cost-incurring downstream advisor (e.g. RAG augmentation that incurs vector-store queries; chat-memory advisors that issue extra LLM calls).

Future Cycles advisors (`CyclesAuthorityAdvisor` etc.) should follow the same precedence range to keep "deny before cost" semantics consistent.

## Wire-call contracts per invocation type

### Non-streaming chat (`chatClient.prompt(...).call()`)

1. `POST /v1/reservations` — body includes subject (tenant/workspace/app/workflow/agent/toolset from `CyclesProperties`), action (`action-kind` / `action-name`), estimate (default-estimate or prompt-derived × estimate-unit), idempotency_key (per-call UUID).
2. If decision is `DENY` → `CyclesBudgetDeniedException` thrown, no LLM call.
3. If decision is `ALLOW`/`ALLOW_WITH_CAPS` → `chain.nextCall(request)` proceeds.
4. On success → `POST /v1/reservations/{id}/commit` with actual computed from response usage:
   - `estimate-unit=TOKENS` + usage present → actual = `usage.getTotalTokens()`.
   - `input-cost-per-token` and/or `output-cost-per-token` set + usage present → actual = `(promptTokens × inputRate) + (completionTokens × outputRate)`.
   - Otherwise → actual = estimate (v0.1.0-compatible fallback).
5. On exception → `POST /v1/reservations/{id}/release` with reason = `chat-call-failed: <ExceptionClass>`, then the original exception is re-thrown.
6. **Commit failure (0.4.0, applies to all three invocation types):** transient (transport / 5xx / 429 incl. bodyless / retryable code) and 401/403 → scheduled on the `CommitRetryEngine` (429 `Retry-After` honored), never thrown in either fail mode; `RESERVATION_EXPIRED` — or a raw 410 status with no parseable error code — → spend recovered via `POST /v1/events` (commit idempotency key, reservation-time subject/action, `recovered_reservation_id` / `recovery_reason` metadata, `overage_policy=ALLOW_IF_AVAILABLE` since 0.4.1); `RESERVATION_FINALIZED` / `IDEMPOTENCY_MISMATCH` → warn only; other genuine 4xx → the lifecycle first releases the reservation itself (`POST .../release`, reason `commit_rejected_<code>`), then the historical fail-open/fail-closed policy (the only place it still applies to commits) — no commit site releases a second time; any other non-2xx status (e.g. 3xx) → warn only, no throw, no schedule.

### Streaming chat (`chatClient.prompt(...).stream()`)

The entire pipeline is wrapped in `Flux.defer(...)`, so all of the steps below execute on subscription (not at assembly). Each subscription to the returned Flux creates its own reservation; resubscribing produces a fresh reservation.

1. Reservation step is identical to non-streaming, but executes on subscription. A denial, and with `fail-open=false` any other reservation failure, surfaces as `onError` to the subscriber rather than as a synchronous throw from `adviseStream`. With `fail-open=true`, a failure that is not a denial lets the stream run without a reservation.
2. If `chain.nextStream(request)` throws during assembly after we reserved → release with reason = `chat-stream-assembly-failed: <ExceptionClass>` and re-throw (becomes `onError`).
3. On natural completion of the upstream → commit using usage from the **last emitted chunk** (most providers populate `Usage` only on the final chunk; some never do, in which case the fallback chain applies the same as non-streaming). Commit runs inside `concatWith(Mono.defer(...))` before the subscriber observes terminal `onComplete`, so a genuine 4xx commit rejection in fail-closed mode surfaces as `onError` to the subscriber, as the non-streaming advisor throws it. Transient, authentication and expiry failures go to durable recovery and the stream completes normally.
4. On `onError` → release with reason = `chat-stream-failed: <ExceptionClass>`.
5. On cancel (subscriber cancels) → release with reason = `chat-stream-cancelled`.

### Tool invocations (when wrapped via `CyclesToolGate.wrap`)

1. `POST /v1/reservations` with `tool-action-kind` (default `tool.call`) and `tool-action-name-prefix + delegate.getToolDefinition().name()`. Prompt-based estimation never applies (no `ChatClientRequest` available), so the estimate is always `default-estimate`.
2. If decision is `DENY` → `CyclesBudgetDeniedException` thrown, wrapped tool is **not** invoked.
3. On `ALLOW` → delegate to wrapped tool.
4. On success → `POST .../commit` with `default-estimate` as actual (no token-usage signal from tools).
5. On `RuntimeException` from the wrapped tool → `POST .../release` with reason = `tool-call-failed: <ExceptionClass>`, then re-throw. The commit runs OUTSIDE this catch: a fail-closed genuine-4xx commit rejection propagates as `IllegalStateException` after the lifecycle's own `commit_rejected_<code>` release — never mislabeled as a tool failure, never double-released.

## Change log

### 0.4.0 — 2026-07-27
Durable commit handling. `commitOrFailOpen` no longer makes one fail-open-swallowed / fail-closed-thrown attempt: it adopts cycles-client-java-spring **0.3.0**'s durability machinery (`CommitRetryEngine` / `JournaledCommitRetryEngine`, from cycles-spring-boot-starter PR #109 / python PR #89 lineage) — transient and 401/403 failures are journaled and retried in both fail modes, `RESERVATION_EXPIRED` spend is recovered via `POST /v1/events`, and only genuine 4xx rejections keep the old fail-open/fail-closed policy. Engine bean shared with the SDK auto-config (fallback registration here); internal-API `reserveOrFailOpen`/`commitOrFailOpen` signatures changed (`ActiveReservation`). See [CHANGELOG.md](./CHANGELOG.md) `[0.4.0]`.

Self-review hardening (same release, PR #70): genuine-4xx commit rejections now release in the lifecycle itself (reason `commit_rejected_<code>`) before the fail policy, harmonizing all three commit sites — the tool path's commit moved out of its invocation try/catch (no more misleading `tool-call-failed` double-release). Raw 410 with unparseable body → event fallback (fleet D1); unclassifiable non-4xx statuses (e.g. 3xx) → warn only. Old constructors marked `@Deprecated` (each builds a live journaled engine — see CHANGELOG "Behavior note"); deprecated `CyclesToolGate` constructors now build one engine per gate, not per `wrap()`.

### Unreleased — 2026-05-13
Build-only patch — no public-API, property-key, or wire-protocol changes. Pinned transitive Netty to **4.1.133.Final** (was 4.1.132.Final, managed by `spring-boot-dependencies:3.5.14`) via a `netty-bom` import placed *before* `spring-boot-dependencies` in both `cycles-spring-ai-starter/pom.xml` and `cycles-spring-ai-demo/pom.xml`. Maven's first-import-wins rule applies because Spring Boot's published BOM bakes in literal Netty versions rather than the `${netty.version}` placeholder, so the property override alone is a no-op. Closes the batch of high/medium Netty CVEs flagged by OSSF Scorecard alert #7: GHSA-mj4r-2hfc-f8p6, GHSA-cm33-6792-r9fm, GHSA-38f8-5428-x5cv, GHSA-57rv-r2g8-2cj3, GHSA-f6hv-jmp6-3vwv, GHSA-m4cv-j2px-7723, GHSA-v8h7-rr48-vmmv, GHSA-xxqh-mfjm-7mv9, GHSA-45q3-82m4-75jr, GHSA-rwm7-x88c-3g2p (HTTP smuggling, HttpClientCodec desync, decompression-bomb DoS, DNS codec input validation, HttpProxyHandler header injection, epoll RST half-close DoS).

### 0.3.1 — 2026-05-12
Documentation-only patch. No public-API or property-key changes vs 0.3.0. Cut to ship corrected `inputCostPerToken` / `outputCostPerToken` javadoc + README examples on Maven Central (the 0.3.0 shipped values were off by 10x — see [CHANGELOG.md](./CHANGELOG.md) `[0.3.1]` for the full explanation).

### 0.3.0 — 2026-05-12
See [CHANGELOG.md](./CHANGELOG.md) for the full entry. Surface deltas vs 0.2.0 are captured in the "added in 0.3.0-SNAPSHOT" sub-tables above (sub-table headers preserve the SNAPSHOT wording for historical context — what landed in which dev cycle; the released version is 0.3.0). New extension points (`SubjectResolver`, `PromptTokenEstimator`) and the `cycles.reservation_id` trace correlation tag; no breaking changes to v0.2.0 callers.

### 0.2.0 — 2026-05-12
See [CHANGELOG.md](./CHANGELOG.md) for the full entry. Surface deltas vs v0.1.0 are captured in the "added in 0.2.0-SNAPSHOT" sub-tables above (the sub-table headers preserve "0.2.0-SNAPSHOT" wording so historical context — what landed in which dev cycle — stays readable; the released version is 0.2.0).

### 0.1.0 — 2026-05-12
Initial public surface. See [CHANGELOG.md](./CHANGELOG.md).
