package io.runcycles.client.java.springai.advisor;

import io.runcycles.client.java.spring.client.DefaultCyclesClient;
import io.runcycles.client.java.spring.config.CyclesProperties;
import io.runcycles.client.java.spring.retry.CommitRetryEngine;
import io.runcycles.client.java.springai.CyclesBudgetDeniedException;
import io.runcycles.client.java.springai.autoconfigure.CyclesSpringAiProperties;
import io.runcycles.client.java.springai.subject.PropertiesSubjectResolver;
import io.runcycles.client.java.springai.tokenizer.CharsPerTokenEstimator;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.QueueDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Wire-level tests for error responses whose body cannot be decoded as JSON (a proxy's
 * HTML page, a truncated body). Uses the real {@link DefaultCyclesClient} against a
 * {@link MockWebServer}, so these pin the behaviour this starter gets from
 * {@code cycles-client-java-spring} 0.3.4+: the response keeps its HTTP status, with
 * error code {@code UNKNOWN} ({@code RESERVATION_EXPIRED} for a 410). With client 0.3.3
 * such a response was a transport error, so a garbled reserve 409 ran the call
 * unbudgeted under {@code fail-open=true}.
 */
class CyclesBudgetLifecycleUnreadableBodyTest {

    private static final String HTML = "<html><body>Error</body></html>";

    private MockWebServer server;
    private CommitRetryEngine retryEngine;
    private CyclesSpringAiProperties springAiProperties;
    private CyclesBudgetLifecycle lifecycle;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        // An unexpected request (such as a release) gets an immediate 404 instead of
        // blocking on an empty queue, so the request-count assertions report it.
        QueueDispatcher dispatcher = new QueueDispatcher();
        dispatcher.setFailFast(true);
        server.setDispatcher(dispatcher);
        server.start();
        WebClient webClient = WebClient.builder()
                .baseUrl(server.url("/").toString())
                .build();

        CyclesProperties cyclesProperties = new CyclesProperties();
        cyclesProperties.setTenant("acme");
        cyclesProperties.setWorkspace("dev");
        cyclesProperties.setApp("spring-ai");

        springAiProperties = new CyclesSpringAiProperties();
        retryEngine = mock(CommitRetryEngine.class);
        lifecycle = new CyclesBudgetLifecycle(new DefaultCyclesClient(webClient), cyclesProperties,
                springAiProperties, new PropertiesSubjectResolver(cyclesProperties),
                new CharsPerTokenEstimator(), retryEngine);
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    void reserve409WithHtmlBodyIsADenialEvenWhenFailOpen() {
        springAiProperties.setFailOpen(true);
        server.enqueue(html(409));

        assertThatThrownBy(() -> lifecycle.reserveOrFailOpen(null))
                .isInstanceOf(CyclesBudgetDeniedException.class)
                .satisfies(ex -> assertThat(((CyclesBudgetDeniedException) ex).getReasonCode())
                        .isEqualTo("UNKNOWN"));
    }

    @Test
    void reserve409WithTruncatedJsonIsADenialEvenWhenFailOpen() {
        springAiProperties.setFailOpen(true);
        server.enqueue(new MockResponse().setResponseCode(409)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"error\": \"BUDGET_EXC"));

        assertThatThrownBy(() -> lifecycle.reserveOrFailOpen(null))
                .isInstanceOf(CyclesBudgetDeniedException.class);
    }

    @Test
    void reserve500WithHtmlBodyKeepsFailOpenHandling() {
        springAiProperties.setFailOpen(true);
        server.enqueue(html(500));

        assertThat(lifecycle.reserveOrFailOpen(null)).isNull();
    }

    @Test
    void commit410WithHtmlBodyRecoversThroughEventFallback() {
        CyclesBudgetLifecycle.ActiveReservation reservation = reserve("res-410");
        server.enqueue(html(410));

        assertThatCode(() -> lifecycle.commitOrFailOpen(reservation, null)).doesNotThrowAnyException();

        verify(retryEngine).scheduleEvent(eq("res-410"), anyMap());
        verify(retryEngine, never()).schedule(anyString(), anyMap(), anyMap(), any());
        assertThat(server.getRequestCount()).isEqualTo(2); // reserve + commit, no release
    }

    @Test
    void commit409WithHtmlBodyIsRetriedNotReleased() {
        CyclesBudgetLifecycle.ActiveReservation reservation = reserve("res-409");
        server.enqueue(html(409));

        assertThatCode(() -> lifecycle.commitOrFailOpen(reservation, null)).doesNotThrowAnyException();

        verify(retryEngine).schedule(eq("res-409"), anyMap(), anyMap(), isNull());
        verify(retryEngine, never()).scheduleEvent(anyString(), anyMap());
        assertThat(server.getRequestCount()).isEqualTo(2); // reserve + commit, no release
    }

    @Test
    void commit2xxStaysOutOfTheRetryEngine() {
        CyclesBudgetLifecycle.ActiveReservation reservation = reserve("res-ok");
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"status\": \"COMMITTED\", \"charged\": {\"unit\": \"USD_MICROCENTS\", \"amount\": 1000}}"));

        lifecycle.commitOrFailOpen(reservation, null);

        verifyNoInteractions(retryEngine);
    }

    private CyclesBudgetLifecycle.ActiveReservation reserve(String reservationId) {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"decision\": \"ALLOW\", \"reservation_id\": \"" + reservationId
                        + "\", \"scope_path\": \"tenant:acme\"}"));
        CyclesBudgetLifecycle.ActiveReservation reservation = lifecycle.reserveOrFailOpen(null);
        assertThat(reservation).isNotNull();
        assertThat(reservation.id()).isEqualTo(reservationId);
        return reservation;
    }

    private static MockResponse html(int status) {
        return new MockResponse().setResponseCode(status)
                .setHeader("Content-Type", "text/html")
                .setBody(HTML);
    }
}
