[![CI](https://github.com/runcycles/cycles-spring-ai-starter/actions/workflows/ci.yml/badge.svg)](https://github.com/runcycles/cycles-spring-ai-starter/actions)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Coverage](https://img.shields.io/badge/coverage-98%25-brightgreen)](https://github.com/runcycles/cycles-spring-ai-starter/actions)

# Cycles Spring AI Starter — runtime authority for Spring AI agents

**Spring AI advisor + auto-configuration that adds budget enforcement to `ChatClient` invocations.** Integrates with the [Cycles Protocol](https://github.com/runcycles/cycles-protocol) for runtime authority over LLM spend, multi-tenant agent governance, and tamper-evident audit. Built for production Spring AI applications that need to gate LLM calls *before* they hit the provider.

Per-call lifecycle: **reserve → call → commit** on success, **reserve → call → release** on exception. When the Cycles server denies the reservation, the LLM call never happens and a `CyclesBudgetDeniedException` is thrown. Compatible with Java 21+ and either Spring Boot 3.5 with Spring AI 1.x or Spring Boot 4.x with Spring AI 2.x.

## Quick start

### 1. Add the dependency

```xml
<dependency>
    <groupId>io.runcycles</groupId>
    <artifactId>cycles-spring-ai-starter</artifactId>
    <version>0.4.4</version>
</dependency>
```

This dependency transitively pulls in [`cycles-client-java-spring`](https://github.com/runcycles/cycles-spring-boot-starter) which provides the underlying HTTP client to the Cycles server.

### 2. Configure connection + subject

In `application.yml`:

```yaml
cycles:
  base-url: http://localhost:7878      # Cycles server URL
  api-key:  ${CYCLES_API_KEY}          # provisioned via Cycles Admin
  tenant:    acme-corp                 # subject defaults applied to every call
  workspace: production
  app:       order-agent

cycles.spring-ai:
  enabled: true                        # default true; set false to bypass
  default-estimate: 1000               # default per-call estimate (USD_MICROCENTS)
  estimate-unit: USD_MICROCENTS        # also accepts TOKENS, CREDITS, RISK_POINTS
  action-kind: llm.chat
  action-name: spring-ai-chat
  fail-open: false                     # true = log + proceed on RESERVE failures; 409 denials still block
                                       # (failed COMMITs are retried durably in both modes)
```

The first block (`cycles.*`) is owned by the underlying `cycles-client-java-spring` SDK; the second block (`cycles.spring-ai.*`) is owned by this starter.

### 3. Use ChatClient normally

```java
@Service
public class OrderAgent {
    private final ChatClient chatClient;

    public OrderAgent(ChatClient.Builder builder) {
        this.chatClient = builder.build();
    }

    public String summarize(String order) {
        // Cycles reserves budget BEFORE this call hits the LLM provider.
        // If the budget is exhausted, CyclesBudgetDeniedException is thrown
        // and the LLM call never happens. On success, usage is committed
        // back to Cycles. On exception, the reservation is released.
        return chatClient.prompt()
                .user("Summarize: " + order)
                .call()
                .content();
    }
}
```

No code changes to your call sites. The advisor is auto-attached to every `ChatClient` built from the auto-configured `ChatClient.Builder` via a `ChatClientCustomizer` bean.

### 4. (Optional) Gate tool invocations

For agents that call tools, wrap each `ToolCallback` with the auto-configured `CyclesToolGate` to reserve / commit / release per tool call. Tool reservations report `tool.call` / `spring-ai-tool:<name>` action labels so they're separable from chat reservations in audit history.

```java
@Configuration
class ToolWiring {
    @Bean
    ToolCallback getWeatherTool(CyclesToolGate cyclesToolGate) {
        ToolCallback raw = MethodToolCallback.builder()
                .toolDefinition(ToolDefinition.builder().name("get_weather").build())
                .toolMethod(...)
                .build();
        return cyclesToolGate.wrap(raw); // ← Cycles-gated
    }
}
```

Tool gating is opt-in: Spring AI doesn't provide a hook to auto-decorate every registered tool, so you choose which tools to gate. Currently tool reservations commit `default-estimate` as actual (tool callbacks don't expose token usage to the gate).

### 5. (Optional) Cycles attribution on observability traces

The auto-configured `CyclesChatClientObservationConvention` appends low-cardinality Cycles attribution tags (`cycles.tenant`, `cycles.workspace`, `cycles.app`, `cycles.action_kind`, `cycles.action_name`) to every chat-client trace and keeps the values that Spring AI adds by default. The tenant, workspace and app tags are the configured defaults, not the output of a custom `SubjectResolver`. Spring AI attaches it to the auto-configured `ChatClient.Builder`, so you don't need to do anything if your application has an `ObservationRegistry`. If you build a `ChatClient` yourself, pass the bean to the `ChatClient.builder(...)` overload that takes an observation convention.

To leave the Cycles tags off your traces, provide your own primary convention:

```java
@Bean
@Primary
ChatClientObservationConvention chatClientObservationConvention() {
    return new DefaultChatClientObservationConvention();
}
```

## How it works

**Non-streaming chat** (`chatClient.prompt(...).call()`):

| Step | Cycles wire call | Spring AI insertion point |
|---|---|---|
| Pre-call | `POST /v1/reservations` with subject + action + estimate | `CallAdvisor.adviseCall(...)` runs at `HIGHEST_PRECEDENCE + 100` |
| Call | (advisor delegates to `chain.nextCall(request)`) | Spring AI continues advisor chain → provider call |
| Commit on success | `POST /v1/reservations/{id}/commit` with actual amount | After `chain.nextCall` returns |
| Release on error | `POST /v1/reservations/{id}/release` with reason | Catch block re-throws original after release |

**Commit durability (0.4.0+).** A commit records spend that already happened, so a failed commit is never silently dropped or thrown away. The starter classifies commit failures the same way as `cycles-client-java-spring` 0.3.0's lifecycle service and hands them to the shared `CommitRetryEngine` (journal-first, exponential backoff, flushed on Spring shutdown):

Rows are checked top to bottom, and the first match wins.

| Commit outcome | Behavior |
|---|---|
| 2xx with an empty body or a decodable JSON object | Success. A 2xx whose body cannot be decoded is reported as a transport error and takes the next row. |
| Transport error / 5xx / 429 (incl. bodyless) / retryable error code, including `UNKNOWN`, which client 0.3.4 (starter 0.4.2+) gives any non-2xx response other than 410 whose body could not be read | Scheduled on the retry engine (a 429's `Retry-After` in seconds is honored up to a one-hour cap; a value too large to parse falls back to normal backoff). Never thrown — in BOTH `fail-open` modes; durability owns transient failures now. |
| 401 / 403 without a retryable error code (an unreadable 401/403 carries `UNKNOWN` and takes the row above) | Error-logged and journaled for replay after credentials are fixed. Never released, never thrown. |
| `RESERVATION_EXPIRED` or raw 410 status (bodyless/mangled body; client 0.3.4 reports an unreadable 410 as `RESERVATION_EXPIRED`) | The server already returned the reserved budget to the pool; a `POST /v1/events` recovery is scheduled on the retry engine (same idempotency key, `recovered_reservation_id` + `recovery_reason` metadata, original subject/action, explicit `overage_policy=ALLOW_IF_AVAILABLE` since 0.4.1, so an inherited budget or tenant `REJECT` cannot refuse it). The server may cap the charge to the remaining balance (down to zero, marking the scope over-limit), and a frozen or closed budget or a closed tenant can still reject the event. |
| `RESERVATION_FINALIZED` / `IDEMPOTENCY_MISMATCH` | Warn only. |
| Other genuine 4xx rejections | The reservation is released best-effort with reason `commit_rejected_<code>` (the server refused the commit, so the held budget is returned), then the only place `fail-open` still applies to commits: fail-open logs, fail-closed throws `IllegalStateException`. Same behavior at all three commit sites (call advisor, stream advisor, tool callback) — no site releases a second time. |
| Any other non-4xx status not covered above (e.g. a bodyless 3xx from a proxy, or a 302 with `INVALID_REQUEST`) | Unclassifiable — warn only; no throw, no schedule, no release. |

**Streaming chat** (`chatClient.prompt(...).stream()`) — same lifecycle adapted to the reactive signal model. The entire pipeline is wrapped in `Flux.defer(...)` so reservation state is per-subscription (no leak when the Flux is assembled but never subscribed; resubscribing gets a fresh reservation):

| Step | Cycles wire call | Reactor signal |
|---|---|---|
| Pre-stream | `POST /v1/reservations` | On subscription (inside `Flux.defer`). A denial surfaces as `onError` to the subscriber — the reactive-idiomatic shape; handle via `.onErrorResume(...)`. Other reservation failures (transport, 5xx) do too with `fail-open=false`; with `fail-open=true` the stream runs without a reservation. |
| Stream | (advisor passes chunks through, tracking last seen) | `doOnNext(lastResponse::set)` |
| Commit on complete | `POST /v1/reservations/{id}/commit` with usage from the last chunk | `concatWith(Mono.defer(...))` after the upstream emits `onComplete`. Commit runs **before** the subscriber observes terminal completion. Since 0.4.0 only a genuine 4xx rejection in fail-closed mode surfaces as `onError` (the lifecycle has already released the rejected reservation with reason `commit_rejected_<code>` before the error — the stream's own `doOnError` release deliberately does not fire for it); transient/auth/expired commit failures go to the durable retry engine and the stream completes normally. |
| Release on error | `POST /v1/reservations/{id}/release` | `doOnError` |
| Release on cancel | `POST /v1/reservations/{id}/release` | `doOnCancel` |
| Release on assembly failure | `POST /v1/reservations/{id}/release` | If `chain.nextStream(request)` throws synchronously after we reserved, we release and re-throw. |

**Tool invocations** (when wrapped via `CyclesToolGate.wrap`):

| Step | Cycles wire call | Tool insertion point |
|---|---|---|
| Pre-call | `POST /v1/reservations` with `tool.call` action kind | Before `delegate.call(...)` |
| Call | (wrapper delegates to the wrapped tool) | Spring AI invokes the tool |
| Commit on success | `POST /v1/reservations/{id}/commit` with `default-estimate` as actual | After delegate returns |
| Release on exception | `POST /v1/reservations/{id}/release` | Wrapper re-throws original after release |

Both chat advisors are registered automatically via Spring AI's `ChatClientCustomizer` mechanism — `ChatClientAutoConfiguration` discovers customizer beans and applies them to the builder. **Simply exposing a `CallAdvisor` bean is not enough** in Spring AI 1.0+ — the customizer is the supported wiring path. Spring AI also attaches the observation convention bean (Quick Start step 5). The tool gate is a bean for explicit opt-in (Quick Start step 4).

## Compatibility

- **Java**: 21+
- **Spring Boot and Spring AI**, in these pairs. CI runs the test suite on each:

| Spring Boot | Spring AI |
|---|---|
| 3.5 | 1.0 or 1.1 |
| 4.0 | 2.0 |
| 4.1, 4.2 | 2.1 |

Spring AI 2.x needs Spring Boot 4, so don't combine it with Spring Boot 3.5. Your application chooses the Spring AI version: the starter declares Spring AI as an optional dependency and does not bring it in.

On Spring Boot 4, use 0.4.3 or later. Versions 0.4.0 to 0.4.2 start only if another library, such as Spring AI's OpenAI module, brings in Jackson 2.

## What's new in `0.4.0`

Fixes the commit-durability defect: previously a failed commit was one synchronous attempt — silently swallowed under `fail-open=true` (spend under-counted) or thrown under `fail-open=false` — and `RESERVATION_EXPIRED` was dropped like any other failure.

- ✅ **Durable commit handling** — adopts the journaled `CommitRetryEngine` machinery from `cycles-client-java-spring` **0.3.0** (cycles-spring-boot-starter PR #109). Transient commit failures (transport, 5xx, 429 with `Retry-After`, retryable codes) and 401/403 are journaled to disk and retried in the background with exponential backoff; pending commits survive JVM restarts and replay on the next run. See the "Commit durability" table above.
- ✅ **`RESERVATION_EXPIRED` spend recovery** — when the reservation expired before the commit landed, the spend is recorded via `POST /v1/events` with the original subject/action, the commit's idempotency key, and recovery markers in metadata.
- ✅ **Shared engine bean** — the SDK's auto-configured `CommitRetryEngine` is reused when present (one journal identity, one retry thread across `@Cycles` methods, chat advisors, and gated tools); the Spring AI auto-config registers a fallback engine bean otherwise. Spring's `DisposableBean` flush drains in-flight retries on shutdown, bounded by `cycles.retry.flush-timeout`.

## What's new in `0.3.0`

Three new extension points and a trace-correlation tag, on top of v0.2.0's full feature surface:

- ✅ **Pluggable `SubjectResolver`** — multi-tenant agents can route the Cycles `Subject` per call (for example one workspace per customer) instead of using the static property defaults. Register a `SubjectResolver` bean and the auto-config's default backs off via `@ConditionalOnMissingBean`. See [Extension points](#extension-points) below.
- ✅ **Pluggable `PromptTokenEstimator`** — replace the v0.2.0 `chars / 4` heuristic with real BPE tokenization. The starter ships a jtokkit-based estimator (`cl100k_base` / `o200k_base` etc. — opt in via `cycles.spring-ai.token-estimator-encoding`) or you can supply your own bean for provider-specific tokenizers.
- ✅ **`cycles.reservation_id` on chat traces** — the `CyclesChatClientObservationConvention` now emits the active reservation id as a high-cardinality KeyValue on every chat-client observation, enabling trace ↔ Cycles reservation correlation in your tracing backend. Opt-out via `cycles.spring-ai.emit-reservation-id-on-trace=false`.
- ✅ **End-to-end integration test** — the test bundle now boots a Spring context with the real auto-configuration and verifies the advisor attachment + reserve/commit lifecycle through a stub `ChatModel`. Closes the "what if a regression breaks the wiring but unit tests still pass?" gap.

## What's new in `0.2.0`

All known limitations from v0.1.0 are addressed:

- ✅ **Streaming chat gating.** `CyclesBudgetStreamAdvisor` mirrors the lifecycle of the non-streaming advisor for `chatClient.prompt(...).stream()` invocations. Reserves before subscribing; commits on stream complete; releases on error or subscriber cancellation. Both advisors are auto-attached to the auto-configured `ChatClient.Builder`.
- ✅ **Real `ChatResponse.Usage` extraction on commit** — when the LLM provider returns usage and either `input-cost-per-token` / `output-cost-per-token` are configured (or `estimate-unit=TOKENS`), the advisor commits the actual cost computed from tokens rather than the estimate. Falls back to estimate-as-actual when usage data is missing. Applies to both the call and stream advisors (the stream advisor uses the last chunk that carried usage).
- ✅ **Prompt-based per-call estimate.** When `cycles.spring-ai.estimate-from-prompt=true` and one of the cost-per-token rates is configured, the pre-call reservation is sized from the prompt's character count (chars / 4 → tokens) rather than the fixed `default-estimate`. Falls back to `default-estimate` when the prompt is empty or rates are zero.
- ✅ **`ToolCallback` decoration.** `CyclesToolCallback` wraps any Spring AI `ToolCallback` with the same reserve / commit / release lifecycle. Users opt in via the auto-configured `CyclesToolGate.wrap(...)` factory. Tool reservations report distinct `tool.call` / `spring-ai-tool:<name>` action labels so they're separable from chat reservations in audit history.
- ✅ **`ObservationConvention` for chat-client traces.** `CyclesChatClientObservationConvention` extends Spring AI's default convention and appends low-cardinality Cycles attribution tags (`cycles.tenant`, `cycles.workspace`, `cycles.app`, `cycles.action_kind`, `cycles.action_name`) to every chat-client observation. Spring AI attaches the bean to the auto-configured `ChatClient.Builder`; see Quick Start step 5 to turn it off.

## Configuration reference

| Property | Default | Description |
|---|---|---|
| `cycles.spring-ai.enabled` | `true` | Master switch. Set false to disable Cycles wiring entirely. |
| `cycles.spring-ai.default-estimate` | `1000` | Default per-call estimate, in the configured unit. Used unless `estimate-from-prompt=true` derives a per-call value from prompt size. |
| `cycles.spring-ai.estimate-unit` | `USD_MICROCENTS` | Unit for the estimate. Cycles `Unit` enum values: `USD_MICROCENTS`, `TOKENS`, `CREDITS`, `RISK_POINTS`. |
| `cycles.spring-ai.action-kind` | `llm.chat` | Action.kind label reported to Cycles. |
| `cycles.spring-ai.action-name` | `spring-ai-chat` | Action.name label reported to Cycles. |
| `cycles.spring-ai.fail-open` | `false` | When true, RESERVE failures that are not denials (transport errors, 5xx, and other non-409 HTTP failures such as 404, plus 409 `IDEMPOTENCY_MISMATCH`) are logged and the LLM call proceeds. Budget denials are always surfaced: a reserve HTTP 409 (other than `IDEMPOTENCY_MISMATCH`) throws `CyclesBudgetDeniedException` in both modes (since 0.4.1). A 409 whose body cannot be decoded as JSON (truncated, or replaced by a proxy) is a denial too since 0.4.2, which depends on `cycles-client-java-spring` 0.3.4; the reason code is `UNKNOWN`. With 0.4.1 and client 0.3.3 such a response was a transport error, so under `fail-open=true` it proceeded. Since 0.4.0 this only governs the reserve side and genuine 4xx commit rejections — transient/auth/expired commit failures are retried durably by the `CommitRetryEngine` in both modes (see "Commit durability"). Retry/journal knobs live under `cycles.retry.*` / `cycles.journal.*` (owned by `cycles-client-java-spring`). |
| `cycles.spring-ai.input-cost-per-token` | `0` | Per-input-token cost in the estimate unit. When set (with `output-cost-per-token`), the advisor commits actual token-based cost instead of the estimate. Example: `250` (= $2.50/1M tokens for OpenAI gpt-4o input, since 1 USD = 100,000,000 USD_MICROCENTS). |
| `cycles.spring-ai.output-cost-per-token` | `0` | Per-output-token cost. Example: `1000` (= $10.00/1M tokens for OpenAI gpt-4o output). |
| `cycles.spring-ai.estimate-from-prompt` | `false` | When `true` and at least one cost-per-token rate is set, sizes the pre-call reservation from the prompt char count (`chars / 4` × combined rate). Falls back to `default-estimate` when the prompt is empty or rates are zero. |
| `cycles.spring-ai.tool-action-kind` | `tool.call` | Action.kind label reported for `CyclesToolCallback`-wrapped tool invocations (distinct from chat's `action-kind`). |
| `cycles.spring-ai.tool-action-name-prefix` | `spring-ai-tool:` | Prefix prepended to the wrapped tool's name to produce the action.name label (e.g. `spring-ai-tool:get_weather`). |
| `cycles.spring-ai.token-estimator-encoding` | _unset_ | When set AND jtokkit is on the classpath, swaps the default chars/4 prompt-token estimator for real BPE encoding. Values: `cl100k_base` (gpt-3.5-turbo, gpt-4), `o200k_base` (gpt-4o family), `p50k_base` / `p50k_edit` / `r50k_base` (older models). Requires adding `com.knuddels:jtokkit:1.1.0` to your app's pom; the dep is `optional=true` on this starter. |
| `cycles.spring-ai.emit-reservation-id-on-trace` | `true` | When the `CyclesChatClientObservationConvention` is in use (the default), emit the active `cycles.reservation_id` as a high-cardinality KeyValue on chat-client observations (enables trace ↔ reservation correlation). Set false to omit when your tracing backend charges by unique tag-value combinations. |

Connection + subject properties (`cycles.base-url`, `cycles.api-key`, `cycles.tenant`, etc.) come from [`cycles-client-java-spring`](https://github.com/runcycles/cycles-spring-boot-starter) — see that repo's README for the full list.

## Extension points

The starter exposes three pluggable beans so you can replace the defaults without touching the advisor code. Each backs off via `@ConditionalOnMissingBean`, so registering your own bean is the only thing you need to do.

### Per-call subject routing — `SubjectResolver`

By default the starter reads tenant/workspace/app/etc. from `cycles.*` properties on every reservation, so every call from a given app gets the same Cycles `Subject`. To attribute calls to your customers, register a `SubjectResolver` bean and the advisor calls it per request. The Cycles server rejects a request whose tenant differs from the API key's tenant with `403 FORBIDDEN`, and the auto-configured client uses one key, so keep `tenant` at that key's tenant and put the customer in `workspace`:

```java
@Bean
public SubjectResolver customerSubjectResolver(CyclesProperties defaults) {
    return request -> {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String customer = (auth != null && auth.isAuthenticated()) ? customerIdOf(auth) : defaults.getWorkspace();
        return Subject.builder()
                .tenant(defaults.getTenant())
                .workspace(customer)
                .app(defaults.getApp())
                .build();
    };
}
```

`customerIdOf` stands for your own lookup from the login to a stable customer ID. Don't use the login name itself: users of one customer would get separate workspaces, and the server rejects characters such as `@`. Spring Security also reports an anonymous request as authenticated, so the lookup has to handle it. The resolver runs on the thread that makes the call or subscribes to the stream, so the security context must be available there.

The `request` parameter is the originating `ChatClientRequest` (or `null` on the tool-gating path — tool callbacks don't carry a request). Implementations should handle `null` defensively, typically by falling back to the property defaults.

### Custom prompt-token estimation — `PromptTokenEstimator`

Default is `CharsPerTokenEstimator` (the v0.2.0 `chars / 4` heuristic). For tighter estimates:

**Option 1: jtokkit (real OpenAI BPE encoding).** Set the property:

```yaml
cycles:
  spring-ai:
    estimate-from-prompt: true
    input-cost-per-token: 250                  # gpt-4o: $2.50/1M tokens × 100M microcents/USD = 250
    output-cost-per-token: 1000                # gpt-4o: $10.00/1M tokens = 1000 microcents/token
    token-estimator-encoding: cl100k_base   # or o200k_base for gpt-4o family
```

Add the jtokkit dep to your app pom (it's `optional=true` on this starter so it's not pulled transitively):

```xml
<dependency>
    <groupId>com.knuddels</groupId>
    <artifactId>jtokkit</artifactId>
    <version>1.1.0</version>
</dependency>
```

When the property is set without the dep on the classpath, the starter logs a WARN at app startup and falls back to chars/4 — you'll see the misconfig immediately, not at first call.

**Option 2: custom bean.** Register your own `PromptTokenEstimator` for provider-specific tokenizers or domain-aware heuristics:

```java
@Bean
public PromptTokenEstimator anthropicTokenEstimator() {
    return request -> /* count tokens using Anthropic's tokenizer */;
}
```

### Trace ↔ reservation correlation

The `CyclesChatClientObservationConvention` (Quick Start step 5) emits `cycles.reservation_id` as a high-cardinality KeyValue on the observation of every chat call that holds a reservation (a call that ran without one under `fail-open=true` has no ID to emit). The advisor stores the reservation id in `request.context()` after a successful reserve; the convention reads it at observation-stop time. Disable via:

```yaml
cycles:
  spring-ai:
    emit-reservation-id-on-trace: false
```

The low-cardinality Cycles attribution tags (`cycles.tenant`, `cycles.workspace`, etc.) are always emitted by the convention regardless of this setting.

## Relationship to cycles-spring-boot-starter

The two Java integrations are **complementary, not competing** — they target different layers of the same problem. This starter actually *depends on* `cycles-spring-boot-starter` and reuses its `CyclesClient`, `CyclesProperties`, and connection plumbing.

### What each one is

| Aspect | [`cycles-spring-boot-starter`](https://github.com/runcycles/cycles-spring-boot-starter) | `cycles-spring-ai-starter` (this repo) |
|---|---|---|
| Maven artifact | `io.runcycles:cycles-client-java-spring` | `io.runcycles:cycles-spring-ai-starter` |
| Integration mechanism | Spring AOP via `@Cycles` annotation | Spring AI `CallAdvisor` + `ChatClientCustomizer` |
| Where it intercepts | Any Java method you annotate | Every `chatClient.prompt(...).call()` invocation |
| Granularity | Method-level, explicit opt-in | Framework-level, transparent |
| Call-site changes | Yes — annotate methods with `@Cycles` | No — wired automatically |
| Estimate computation | SpEL: `@Cycles("#tokens * 10")` (dynamic per-call) | `default-estimate`, or prompt-char × token-rate when `estimate-from-prompt=true` |
| Subject routing | SpEL: can pull the workspace from method args | Property defaults, or per-call via a custom `SubjectResolver` bean (see [Extension points](#extension-points)) |
| Knows about LLMs? | No — generic | Yes — Spring AI ChatClient specific |
| Scope | Any cost-incurring Java code | Only Spring AI chat calls |

In one line: the Java/Spring starter is a **method-level** integration where you decide where to put the gates. This starter is a **framework-level** integration where every Spring AI call surface is gated transparently.

### When to use which

**Use [`cycles-spring-boot-starter`](https://github.com/runcycles/cycles-spring-boot-starter) when:**

- You call LLMs through code that is **not** Spring AI's `ChatClient` — direct HTTP calls, custom OpenAI / Anthropic / Bedrock SDKs, LangChain4j, in-house wrappers, etc.
- You want **per-method dynamic estimates** via SpEL (e.g. `@Cycles("#tokens * 10")` where `#tokens` is a method arg).
- You want **per-method subject routing** — take the workspace from a DTO, request context, or thread-local.
- You want **explicit control** over which methods are gated, not blanket coverage.
- You're cost-gating non-LLM operations: vector-store queries, document processing, third-party metered APIs.
- You're not using Spring AI at all.

**Use `cycles-spring-ai-starter` (this repo) when:**

- You're using Spring AI's `ChatClient` as your LLM call surface.
- You want **transparent gating** of every chat call without touching call sites.
- You want **minimal integration friction** — add the dep, set 6 properties, done. (Per-call estimates from prompt size are available via `estimate-from-prompt=true`; for richer dynamic estimates use the `cycles-spring-boot-starter` SpEL surface.)

**Use both when:**

- You have a Spring AI app that *also* has non-Spring-AI cost-incurring code (e.g., a service method that runs a vector-store query and then a Spring AI chat call — the vector store has cost, the chat has cost).
- They wire on different conditions and don't conflict at the bean-wiring layer.

Because this starter declares a dependency on `cycles-client-java-spring`, the `@Cycles` annotation is *always* on your classpath when you use this starter — no need to explicitly add the other dependency to use both.

### ⚠️ The double-charge gotcha

The two starters are designed to coexist, but you can accidentally double-charge if you wrap a Spring AI chat call inside an `@Cycles`-annotated method:

```java
@Service
class SummaryService {
    @Cycles("#tokens * 10")                       // ← Reservation #1 (AOP)
    public String summarize(String text, int tokens) {
        return chatClient.prompt()                // ← Reservation #2 (Spring AI advisor)
                         .user(text)
                         .call()
                         .content();
    }
}
```

That method consumes budget *twice* for one user-perceivable operation. Both reservations charge against the same budget.

**Rule of thumb:** pick one strategy per call path.

| Your call path | Use |
|---|---|
| Spring AI `ChatClient.call()` directly | `cycles-spring-ai-starter` alone — don't also `@Cycles` the caller |
| LLM via a non-Spring-AI client | `cycles-spring-boot-starter` with `@Cycles` on the method |
| Non-LLM cost-incurring operation | `cycles-spring-boot-starter` with `@Cycles` on the method |
| Method that *both* does non-LLM work *and* a Spring AI chat call | Either `@Cycles` (charging once for the whole method) **or** let the Spring AI advisor handle just the chat part — not both |

### One-line recommendation

- **Pure Spring AI app**: this starter alone. Transparent gating, no code changes.
- **Pure non-Spring-AI Java/Spring app**: [`cycles-spring-boot-starter`](https://github.com/runcycles/cycles-spring-boot-starter) with `@Cycles` on the methods that cost money.
- **Mixed**: depend on this starter (you get the other transitively), use `@Cycles` for non-LLM paths, let the Spring AI advisor handle Spring AI paths, and don't combine them on the same path.

## Project layout

```
cycles-spring-ai-starter/
├── cycles-spring-ai-starter/        ← the library (published to Maven Central)
└── cycles-spring-ai-demo/           ← a runnable demo app (not published)
```

## Development

Building from source requires Java 21 and Maven 3.9.0 or later.

```bash
mvn -B verify --file cycles-spring-ai-starter/pom.xml
mvn -B install --file cycles-spring-ai-starter/pom.xml -DskipTests
mvn -B verify --file cycles-spring-ai-demo/pom.xml
```

(In Claude Code remote environments, use `mvn-proxy` instead of `mvn` — see [CLAUDE.md](./CLAUDE.md).)

## Releasing

The project uses Maven [CI-friendly versions](https://maven.apache.org/maven-ci-friendly.html) via the `${revision}` property, driven from `.mvn/maven.config` at the repo root. Both poms (starter + demo) declare `<version>${revision}</version>` and the demo's dep on the starter uses `${revision}` as well, so a version bump is a single-line edit.

```text
# .mvn/maven.config (single source of truth — applies to every mvn invocation)
-Drevision=X.Y.Z-SNAPSHOT
```

The inline `<revision>` defaults in each pom's `<properties>` block should be kept in lockstep with `.mvn/maven.config` so the flattened pom that ships to Maven Central doesn't carry stale `<revision>` metadata. (The `flatten-maven-plugin`'s `resolveCiFriendliesOnly` mode resolves `<version>` but preserves the `<properties>` block as-is, so an IDE or build that bypasses `.mvn/maven.config` reads the inline default — and the published pom carries it verbatim.)

To cut a release (concrete example: cutting `X.Y.Z` from a `X.Y.Z-SNAPSHOT` dev branch):

1. Edit `.mvn/maven.config`: `-Drevision=X.Y.Z-SNAPSHOT` → `-Drevision=X.Y.Z`. Also bump the inline `<revision>` defaults in both poms to `X.Y.Z` to match. Commit and push to `main`.
2. Create a **GitHub Release** for the new version (e.g. via `gh release create vX.Y.Z --generate-notes` or the GitHub UI). Creating the release also creates the tag if it doesn't exist. The publish workflow triggers on `release: [created]` — **pushing a bare tag does not trigger publishing**, only the release event does.
3. The publish workflow checks `mvn help:evaluate -Dexpression=project.version` against the tag — both now read `X.Y.Z` from `.mvn/maven.config`, so the version-vs-tag gate passes and the artifact deploys to Maven Central.
4. After the release ships, bump `.mvn/maven.config` and the inline pom `<revision>` defaults to the next SNAPSHOT (e.g. `X.Y.Z+1-SNAPSHOT` or `X.Y+1.0-SNAPSHOT`). Commit, push.

To test a release build without publishing (e.g. to verify GPG signing works on a new key): trigger the publish workflow via `workflow_dispatch` from the Actions tab. That runs the `test-release-build` job only — no deploy.

The `flatten-maven-plugin` (configured on both poms in `resolveCiFriendliesOnly` mode) substitutes `${revision}` with the resolved value at `process-resources` and produces a `.flattened-pom.xml` that gets installed/deployed. Sonatype Central requires a literal version in the published pom; non-CI-friendly properties (BOM versions, etc.) remain as `${...}` in the published pom and are interpolated against the same pom's `<properties>` block at consumer-resolve time — the standard behavior.

## License

Apache 2.0 — see [LICENSE](./LICENSE).

## Org-wide policies

- [Security Policy](https://github.com/runcycles/.github/blob/main/SECURITY.md)
- [Code of Conduct](https://github.com/runcycles/.github/blob/main/CODE_OF_CONDUCT.md)
- [Contributing Guide](https://github.com/runcycles/.github/blob/main/CONTRIBUTING.md)
