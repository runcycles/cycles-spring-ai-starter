package io.runcycles.client.java.springai.subject;

import io.runcycles.client.java.spring.model.Subject;
import org.springframework.ai.chat.client.ChatClientRequest;

/**
 * Resolves the Cycles {@link Subject} attribution for an in-flight reservation.
 *
 * <p>The default auto-configured implementation ({@code PropertiesSubjectResolver}) reads
 * tenant/workspace/app/workflow/agent/toolset from {@code CyclesProperties}, so every
 * call from a given app gets the same subject. Multi-tenant agents typically need
 * per-request attribution, for example one workspace per customer. To do that, register your own {@code SubjectResolver} bean;
 * the default backs off via {@code @ConditionalOnMissingBean}.
 *
 * <p>Keep the tenant at the one that the configured API key belongs to: the Cycles server
 * rejects any other with {@code 403 FORBIDDEN}. Subject values may contain only letters,
 * digits, {@code _}, {@code .} and {@code -}, so don't pass a login name such as an email
 * address.
 *
 * <p>Example: workspace from the Spring Security principal, where {@code customerIdOf} is
 * your own lookup from the login to a stable customer ID. Spring Security also reports an
 * anonymous request as authenticated, so the lookup has to handle it.
 *
 * <pre>{@code
 * @Bean
 * public SubjectResolver customerSubjectResolver(CyclesProperties defaults) {
 *     return request -> {
 *         var auth = SecurityContextHolder.getContext().getAuthentication();
 *         String customer = (auth != null && auth.isAuthenticated()) ? customerIdOf(auth) : defaults.getWorkspace();
 *         return Subject.builder()
 *                 .tenant(defaults.getTenant())
 *                 .workspace(customer)
 *                 .app(defaults.getApp())
 *                 .build();
 *     };
 * }
 * }</pre>
 *
 * <p>The {@code request} parameter is the originating {@link ChatClientRequest} and may
 * be {@code null} when the resolver is invoked from a non-chat code path (tool gating —
 * tool callbacks don't carry a ChatClientRequest). Implementations should handle the
 * null case defensively, typically by falling back to the property-derived subject.
 */
@FunctionalInterface
public interface SubjectResolver {

    /**
     * Resolves the subject attribution for the given chat request.
     *
     * @param request the originating chat request, or {@code null} when invoked from a
     *                tool-gating path (no chat request is available).
     * @return the resolved subject; must not be {@code null}.
     */
    Subject resolveSubject(ChatClientRequest request);
}
