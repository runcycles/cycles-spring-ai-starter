package io.runcycles.client.java.springai.observation;

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.runcycles.client.java.spring.config.CyclesProperties;
import io.runcycles.client.java.springai.autoconfigure.CyclesSpringAiProperties;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;
import org.springframework.ai.chat.client.observation.DefaultChatClientObservationConvention;

/**
 * Spring AI observation convention that augments chat-client traces with Cycles
 * attribution tags. Keeps all of Spring AI's default keys and appends the static
 * attribution dimensions configured on this app's Cycles starter:
 *
 * <ul>
 *   <li>{@code cycles.tenant}</li>
 *   <li>{@code cycles.workspace}</li>
 *   <li>{@code cycles.app}</li>
 *   <li>{@code cycles.action_kind}</li>
 *   <li>{@code cycles.action_name}</li>
 * </ul>
 *
 * <p>All values above are low-cardinality (small enumerable sets), so they are
 * suitable as metric dimensions and trace tags.
 *
 * <p>Additionally, when {@code cycles.spring-ai.emit-reservation-id-on-trace=true}
 * (the default), the convention also emits the active Cycles reservation id as a
 * <em>high-cardinality</em> KeyValue on each observation:
 *
 * <ul>
 *   <li>{@code cycles.reservation_id}</li>
 * </ul>
 *
 * <p>This enables trace ↔ Cycles reservation correlation in tracing backends. The
 * reservation id is high-cardinality (one unique value per chat call), so it's
 * intentionally kept off the low-cardinality metrics path. Set the property to false
 * to omit it (e.g. when your tracing backend charges by unique tag-value combinations).
 *
 * <p>The starter registers this class as a bean, and Spring AI attaches it to the
 * auto-configured {@code ChatClient.Builder} when it is the only or the primary
 * {@code ChatClientObservationConvention} bean. To leave these tags off, provide another
 * convention as a {@code @Primary} bean.
 */
public class CyclesChatClientObservationConvention extends DefaultChatClientObservationConvention {

    private final CyclesProperties cyclesProperties;
    private final CyclesSpringAiProperties springAiProperties;

    /**
     * Constructs the convention.
     *
     * @param cyclesProperties   SDK-level configuration (subject defaults).
     * @param springAiProperties Spring AI integration configuration.
     */
    public CyclesChatClientObservationConvention(CyclesProperties cyclesProperties,
                                                 CyclesSpringAiProperties springAiProperties) {
        this.cyclesProperties = cyclesProperties;
        this.springAiProperties = springAiProperties;
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(ChatClientObservationContext context) {
        return super.getLowCardinalityKeyValues(context).and(cyclesKeyValues());
    }

    @Override
    public KeyValues getHighCardinalityKeyValues(ChatClientObservationContext context) {
        ChatClientRequest request = context == null ? null : context.getRequest();
        if (request == null || request.prompt() == null || request.context() == null) {
            // Spring AI always supplies these; its default values cannot be read without them.
            return KeyValues.empty();
        }
        KeyValues defaults = super.getHighCardinalityKeyValues(context);
        // The advisor stores the ID after a successful reserve. There is none when a
        // fail-open call runs without a reservation.
        Object reservationId = request.context().get(CyclesObservationContextKeys.RESERVATION_ID);
        if (reservationId == null || !springAiProperties.isEmitReservationIdOnTrace()) {
            return defaults;
        }
        return defaults.and(KeyValue.of(CyclesObservationContextKeys.RESERVATION_ID, reservationId.toString()));
    }

    private KeyValues cyclesKeyValues() {
        return KeyValues.of(
                KeyValue.of("cycles.tenant",      nonNullOrUnknown(cyclesProperties.getTenant())),
                KeyValue.of("cycles.workspace",   nonNullOrUnknown(cyclesProperties.getWorkspace())),
                KeyValue.of("cycles.app",         nonNullOrUnknown(cyclesProperties.getApp())),
                KeyValue.of("cycles.action_kind", nonNullOrUnknown(springAiProperties.getActionKind())),
                KeyValue.of("cycles.action_name", nonNullOrUnknown(springAiProperties.getActionName()))
        );
    }

    private static String nonNullOrUnknown(String value) {
        return value == null ? "unknown" : value;
    }
}
