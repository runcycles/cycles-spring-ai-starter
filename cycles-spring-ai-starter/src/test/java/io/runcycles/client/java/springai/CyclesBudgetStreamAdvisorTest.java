package io.runcycles.client.java.springai;

import io.runcycles.client.java.spring.client.CyclesClient;
import io.runcycles.client.java.spring.config.CyclesProperties;
import io.runcycles.client.java.spring.model.CommitRequest;
import io.runcycles.client.java.spring.model.CyclesResponse;
import io.runcycles.client.java.spring.model.ReleaseRequest;
import io.runcycles.client.java.spring.model.ReservationCreateRequest;
import io.runcycles.client.java.spring.retry.CommitRetryEngine;
import io.runcycles.client.java.springai.advisor.CyclesBudgetStreamAdvisor;
import io.runcycles.client.java.springai.autoconfigure.CyclesSpringAiProperties;
import io.runcycles.client.java.springai.subject.PropertiesSubjectResolver;
import io.runcycles.client.java.springai.tokenizer.CharsPerTokenEstimator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link CyclesBudgetStreamAdvisor}. Uses Mockito to stub Cycles wire
 * calls and Reactor's StepVerifier to drive the Flux lifecycle (complete / error /
 * cancel) without a real provider.
 */
@ExtendWith(MockitoExtension.class)
class CyclesBudgetStreamAdvisorTest {

    @Mock CyclesClient cyclesClient;
    @Mock StreamAdvisorChain chain;
    @Mock ChatClientRequest request;
    @Mock ChatClientResponse chunk1;
    @Mock ChatClientResponse chunk2;
    @Mock CommitRetryEngine retryEngine;

    private CyclesProperties cyclesProperties;
    private CyclesSpringAiProperties springAiProperties;
    private CyclesBudgetStreamAdvisor advisor;

    @BeforeEach
    void setUp() {
        cyclesProperties = new CyclesProperties();
        cyclesProperties.setTenant("acme");
        cyclesProperties.setWorkspace("dev");
        cyclesProperties.setApp("spring-ai");

        springAiProperties = new CyclesSpringAiProperties();

        // Mocked retry engine: commit-failure tests verify durable scheduling without
        // a real background executor or journal.
        advisor = new CyclesBudgetStreamAdvisor(cyclesClient, cyclesProperties, springAiProperties,
                new PropertiesSubjectResolver(cyclesProperties), new CharsPerTokenEstimator(),
                retryEngine);
    }

    // ---- Metadata --------------------------------------------------------

    @Test
    void nameIsCyclesBudgetStream() {
        assertThat(advisor.getName()).isEqualTo("cycles-budget-stream");
    }

    @Test
    void orderMatchesCallAdvisor() {
        assertThat(advisor.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 100);
    }

    // ---- Happy path: stream completes → commit ---------------------------

    @Test
    void streamCompleteCommitsReservation() {
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-1"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));
        when(cyclesClient.commitReservation(eq("res-1"), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1, chunk2)
                .verifyComplete();

        verify(cyclesClient).commitReservation(eq("res-1"), any(CommitRequest.class));
        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
    }

    @Test
    void streamCompleteUsesLastChunkUsageForCommit() {
        // Provider populates Usage only on the last chunk (typical of OpenAI streaming).
        springAiProperties.setInputCostPerToken(25L);
        springAiProperties.setOutputCostPerToken(100L);

        // chunk1 has no usage (mock default — chatResponse() returns null)
        // chunk2 has full usage
        ChatResponse last = mock(ChatResponse.class);
        ChatResponseMetadata metadata = mock(ChatResponseMetadata.class);
        Usage usage = mock(Usage.class);
        when(chunk2.chatResponse()).thenReturn(last);
        when(last.getMetadata()).thenReturn(metadata);
        when(metadata.getUsage()).thenReturn(usage);
        when(usage.getPromptTokens()).thenReturn(200);
        when(usage.getCompletionTokens()).thenReturn(80);

        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-2"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));
        ArgumentCaptor<CommitRequest> commitCaptor = ArgumentCaptor.forClass(CommitRequest.class);
        when(cyclesClient.commitReservation(anyString(), commitCaptor.capture()))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1, chunk2)
                .verifyComplete();

        // (200 * 25) + (80 * 100) = 5000 + 8000 = 13000
        assertThat(commitCaptor.getValue().getActual().getAmount()).isEqualTo(13000L);
    }

    // ---- Error path: stream errors → release -----------------------------

    @Test
    void streamErrorReleasesReservation() {
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-3"));
        RuntimeException streamFailure = new RuntimeException("provider timeout");
        when(chain.nextStream(request)).thenReturn(Flux.error(streamFailure));
        when(cyclesClient.releaseReservation(anyString(), any(ReleaseRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .verifyErrorMatches(t -> t == streamFailure);

        verify(cyclesClient).releaseReservation(eq("res-3"), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    @Test
    void streamErrorAfterPartialEmissionStillReleases() {
        // Emit chunk1, then error. Commit should not happen, release should.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-4"));
        RuntimeException streamFailure = new RuntimeException("mid-stream failure");
        when(chain.nextStream(request))
                .thenReturn(Flux.just(chunk1).concatWith(Flux.error(streamFailure)));
        when(cyclesClient.releaseReservation(anyString(), any(ReleaseRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1)
                .verifyErrorMatches(t -> t == streamFailure);

        verify(cyclesClient).releaseReservation(eq("res-4"), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    // ---- Cancel path: subscriber cancels → release -----------------------

    @Test
    void streamCancelReleasesReservation() {
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-5"));
        // Emit a few items but the consumer cancels after taking 1.
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));
        when(cyclesClient.releaseReservation(anyString(), any(ReleaseRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain).take(1))
                .expectNext(chunk1)
                .verifyComplete();

        verify(cyclesClient).releaseReservation(eq("res-5"), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    // ---- Reservation denial --------------------------------------------

    @Test
    void live409DenialSurfacesAsOnErrorEvenWhenFailOpen() {
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(CyclesResponse.httpError(409, "frozen", Map.of("error", "BUDGET_FROZEN")));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CyclesBudgetDeniedException.class);
                    assertThat(((CyclesBudgetDeniedException) error).getReasonCode()).isEqualTo("BUDGET_FROZEN");
                })
                .verify();
        verifyNoInteractions(chain);
    }

    @Test
    void reserveDenySurfacesAsOnErrorOnSubscription() {
        // Because the whole adviseStream pipeline is wrapped in Flux.defer, the reserve
        // happens at subscription time, not at assembly time. A denial therefore surfaces
        // as an onError on the Flux rather than as a synchronous throw from adviseStream.
        // This is the reactive-idiomatic shape — subscribers can branch with onErrorResume.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of(
                        "decision", "DENY",
                        "reason_code", "BUDGET_EXCEEDED",
                        "scope_path", "tenant/acme"
                )));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CyclesBudgetDeniedException.class);
                    assertThat(((CyclesBudgetDeniedException) error).getReasonCode())
                            .isEqualTo("BUDGET_EXCEEDED");
                })
                .verify();

        // Chain is never engaged because reserve failed before chain.nextStream was called.
        verifyNoInteractions(chain);
    }

    @Test
    void reserveTransportFailureSurfacesAsOnErrorWhenFailClosed() {
        // Fail-closed transport failure on reserve now becomes onError (was previously
        // a synchronous throw). Subscribers handle it as any other stream failure.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenThrow(new RuntimeException("connection refused"));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(IllegalStateException.class);
                    assertThat(error.getMessage()).contains("Cycles reservation failed");
                })
                .verify();

        verifyNoInteractions(chain);
    }

    @Test
    void noReservationHappensWhenFluxIsNeverSubscribed() {
        // Pre-refactor bug: reserveOrFailOpen ran at adviseStream assembly time. A caller
        // that built the Flux but never subscribed would leak a reservation server-side
        // (until TTL). Post-refactor: defer ensures reserve runs at subscription time only.
        Flux<ChatClientResponse> stream = advisor.adviseStream(request, chain);

        // Built the Flux but did NOT subscribe. No reservation should have been created.
        verifyNoInteractions(cyclesClient);
        verifyNoInteractions(chain);
        // (the returned Flux is otherwise unused; we just verify the side effects)
        assertThat(stream).isNotNull();
    }

    @Test
    void eachSubscriptionGetsItsOwnReservation() {
        // Pre-refactor bug: assembly-time reserve meant resubscribing to the same Flux
        // reused one reservationId across subscriptions, with the second subscription
        // attempting commit/release on an already-finalized reservation. Defer fixes this.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-sub-1"))
                .thenReturn(reservationAllow("res-sub-2"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1));
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        Flux<ChatClientResponse> stream = advisor.adviseStream(request, chain);

        StepVerifier.create(stream).expectNext(chunk1).verifyComplete();
        StepVerifier.create(stream).expectNext(chunk1).verifyComplete();

        // Two distinct reservations created and committed.
        verify(cyclesClient).commitReservation(eq("res-sub-1"), any(CommitRequest.class));
        verify(cyclesClient).commitReservation(eq("res-sub-2"), any(CommitRequest.class));
    }

    @Test
    void chainAssemblyFailureReleasesReservation() {
        // chain.nextStream(request) throws synchronously during assembly. We already
        // reserved — must release rather than leak, then propagate the throw as onError.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-assembly"));
        RuntimeException assemblyFailure = new RuntimeException("upstream advisor blew up");
        when(chain.nextStream(request)).thenThrow(assemblyFailure);
        when(cyclesClient.releaseReservation(anyString(), any(ReleaseRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(assemblyFailure))
                .verify();

        verify(cyclesClient).releaseReservation(eq("res-assembly"), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    @Test
    void chainAssemblyFailureUnderFailOpenReserveSkipDoesNotAttemptRelease() {
        // fail-open + reserve transport failure → reservationId=null. Then chain.nextStream
        // throws during assembly. We should NOT attempt to release (no reservation to
        // release) and we should propagate the assembly failure as onError.
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenThrow(new RuntimeException("connection refused"));
        RuntimeException assemblyFailure = new RuntimeException("upstream advisor blew up");
        when(chain.nextStream(request)).thenThrow(assemblyFailure);

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(assemblyFailure))
                .verify();

        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
    }

    @Test
    void commitTransportFailureOnStreamCompleteSchedulesRetryEvenWhenFailClosed() {
        // Since durable commit handling, a transient commit failure no longer fails
        // the stream in fail-closed mode: the spend already happened, so the failed
        // commit is handed to the retry engine and the stream completes normally.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-commit-fail"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1));
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenThrow(new RuntimeException("commit transport failure"));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1)
                .verifyComplete();

        verify(retryEngine).schedule(eq("res-commit-fail"), anyMap(), anyMap(), isNull());
        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
    }

    @Test
    void commitTransportFailureOnStreamCompleteSchedulesRetryWhenFailOpen() {
        // fail-open=true: pre-0.4.0 the failed commit was logged and silently dropped.
        // Durability owns it now — scheduled on the retry engine, stream completes.
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-commit-open"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1));
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenThrow(new RuntimeException("commit transport failure"));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1)
                .verifyComplete();

        verify(retryEngine).schedule(eq("res-commit-open"), anyMap(), anyMap(), isNull());
    }

    @Test
    void commitGenuine4xxRejectionOnStreamCompleteSurfacesAsOnErrorWhenFailClosed() {
        // The concatWith(Mono.defer(...)) shape still matters: a genuine 4xx rejection
        // in fail-closed mode is the one remaining commit failure that throws, and it
        // must surface as onError to the subscriber (not vanish in doFinally). The
        // doOnError release hook is attached UPSTREAM of the commit Mono, so it does
        // not fire for this error — correct, because the lifecycle already released
        // the rejected reservation itself: exactly ONE release, with the
        // commit_rejected reason (never a misleading chat-stream-failed one).
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-commit-rejected"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1));
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.httpError(400, "bad request",
                        Map.of("error", "INVALID_REQUEST")));
        when(cyclesClient.releaseReservation(eq("res-commit-rejected"), any(ReleaseRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1)
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(IllegalStateException.class);
                    assertThat(error.getMessage()).contains("commit HTTP failure");
                })
                .verify();

        ArgumentCaptor<ReleaseRequest> release = ArgumentCaptor.forClass(ReleaseRequest.class);
        verify(cyclesClient, times(1)).releaseReservation(eq("res-commit-rejected"), release.capture());
        assertThat(release.getValue().getReason()).isEqualTo("commit_rejected_INVALID_REQUEST");
        verifyNoInteractions(retryEngine);
    }

    @Test
    void emptyStreamCompletesAndCommitsWithEstimate() {
        // Flux completes without emitting any chunks. lastResponse stays null, so
        // the lifecycle commits the estimate as actual (no usage to derive from).
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-empty"));
        when(chain.nextStream(request)).thenReturn(Flux.empty());
        ArgumentCaptor<CommitRequest> commitCaptor = ArgumentCaptor.forClass(CommitRequest.class);
        when(cyclesClient.commitReservation(anyString(), commitCaptor.capture()))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .verifyComplete();

        verify(cyclesClient).commitReservation(eq("res-empty"), any(CommitRequest.class));
        assertThat(commitCaptor.getValue().getActual().getAmount()).isEqualTo(1000L); // default estimate
    }

    @Test
    void failOpenReserveSkipsReleaseOnStreamError() {
        // fail-open + reserve transport failure → reservationId=null. When stream then
        // errors, release should NOT be called (no reservation to release).
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenThrow(new RuntimeException("connection refused"));
        RuntimeException streamFailure = new RuntimeException("provider error");
        when(chain.nextStream(request)).thenReturn(Flux.error(streamFailure));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .verifyErrorMatches(t -> t == streamFailure);

        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    @Test
    void failOpenReserveSkipsReleaseOnStreamCancel() {
        // fail-open + reserve transport failure → reservationId=null. When subscriber
        // cancels, release should NOT be called.
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenThrow(new RuntimeException("connection refused"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));

        StepVerifier.create(advisor.adviseStream(request, chain).take(1))
                .expectNext(chunk1)
                .verifyComplete();

        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
    }

    // ---- Prompt-based reservation estimate also applies to streaming ---

    @Test
    void streamReservationUsesPromptBasedEstimateWhenEnabledAndRatesSet() {
        // Pins the contract that estimate-from-prompt works for the stream advisor too,
        // not just the call advisor — both route through the shared CyclesBudgetLifecycle.
        springAiProperties.setEstimateFromPrompt(true);
        springAiProperties.setInputCostPerToken(25L);
        springAiProperties.setOutputCostPerToken(100L);

        String promptText = "Stream this summary of the operator manual for chapter 3.";
        Prompt prompt = new Prompt(List.of(new UserMessage(promptText)));
        when(request.prompt()).thenReturn(prompt);

        long expectedEstimate = (((long) promptText.length()) / 4L) * (25L + 100L);

        ArgumentCaptor<ReservationCreateRequest> reserveCaptor =
                ArgumentCaptor.forClass(ReservationCreateRequest.class);
        when(cyclesClient.createReservation(reserveCaptor.capture()))
                .thenReturn(reservationAllow("res-stream-prompt"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1, chunk2)
                .verifyComplete();

        assertThat(reserveCaptor.getValue().getEstimate().getAmount()).isEqualTo(expectedEstimate);
    }

    @Test
    void reserveTransportFailureProceedsWhenFailOpen() {
        // fail-open=true → reservation is null → stream proceeds without budget gate.
        // commit/release are skipped because there's no reservation.
        springAiProperties.setFailOpen(true);
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenThrow(new RuntimeException("connection refused"));
        when(chain.nextStream(request)).thenReturn(Flux.just(chunk1, chunk2));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNext(chunk1, chunk2)
                .verifyComplete();

        verify(cyclesClient, never()).commitReservation(anyString(), any(CommitRequest.class));
        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
    }

    // ---- Defensive: null request ----------------------------------------

    @Test
    void doesNotPutReservationIdInContextWhenRequestIsNull() {
        // Defensive: theme C's `request != null` short-circuit fires when the advisor
        // gets a null ChatClientRequest. Mirror of the equivalent test on the
        // non-streaming advisor — pins the short-circuit branch in the stream advisor.
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-null-req"));
        when(chain.nextStream(null)).thenReturn(Flux.empty());
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(advisor.adviseStream(null, chain)).verifyComplete();

        verify(cyclesClient).commitReservation(eq("res-null-req"), any(CommitRequest.class));
        verify(cyclesClient, never()).releaseReservation(anyString(), any(ReleaseRequest.class));
    }

    // ---- Backward-compat constructor variants ----------------------------

    @Test
    void fourArgConstructorWithSubjectResolverWorks() {
        // The intermediate 4-arg constructor (SubjectResolver but no PromptTokenEstimator)
        // is preserved for direct-instantiation callers between v0.2.0 and v0.3.0 that
        // pass a subject resolver but rely on the default chars/4 estimator.
        CyclesBudgetStreamAdvisor fourArg = new CyclesBudgetStreamAdvisor(
                cyclesClient, cyclesProperties, springAiProperties,
                new PropertiesSubjectResolver(cyclesProperties));

        // Exercise the constructor body via a real subscription so the lifecycle
        // is observably-constructed (vs just `assertThat(notNull)` which leaves
        // the lifecycle assignment uncovered in the eyes of jacoco).
        when(cyclesClient.createReservation(any(ReservationCreateRequest.class)))
                .thenReturn(reservationAllow("res-4arg"));
        when(chain.nextStream(request)).thenReturn(Flux.empty());
        when(cyclesClient.commitReservation(anyString(), any(CommitRequest.class)))
                .thenReturn(CyclesResponse.success(200, Map.of()));

        StepVerifier.create(fourArg.adviseStream(request, chain)).verifyComplete();
        verify(cyclesClient).commitReservation(eq("res-4arg"), any(CommitRequest.class));
    }

    // ---- Helpers ---------------------------------------------------------

    private static CyclesResponse<Map<String, Object>> reservationAllow(String reservationId) {
        return CyclesResponse.success(200, Map.of(
                "decision", "ALLOW",
                "reservation_id", reservationId,
                "scope_path", "tenant/acme"
        ));
    }
}
