package io.runcycles.client.java.springai.autoconfigure;

import io.runcycles.client.java.spring.autoconfigure.CyclesAutoConfiguration;
import io.runcycles.client.java.spring.client.CyclesClient;
import io.runcycles.client.java.spring.config.CyclesProperties;
import io.runcycles.client.java.spring.retry.CommitRetryEngine;
import io.runcycles.client.java.spring.retry.JournaledCommitRetryEngine;
import io.runcycles.client.java.springai.advisor.CyclesBudgetAdvisor;
import io.runcycles.client.java.springai.advisor.CyclesBudgetStreamAdvisor;
import io.runcycles.client.java.springai.observation.CyclesChatClientObservationConvention;
import io.runcycles.client.java.springai.subject.PropertiesSubjectResolver;
import io.runcycles.client.java.springai.subject.SubjectResolver;
import io.runcycles.client.java.springai.tokenizer.CharsPerTokenEstimator;
import io.runcycles.client.java.springai.tokenizer.JtokkitPromptTokenEstimator;
import io.runcycles.client.java.springai.tokenizer.PromptTokenEstimator;
import io.runcycles.client.java.springai.tool.CyclesToolGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ClassUtils;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration for the Cycles Spring AI integration.
 *
 * <p>Registers when Spring AI's {@link ChatClient} is on the classpath, the underlying
 * {@link CyclesClient} bean exists (provided by {@code cycles-client-java-spring}'s
 * auto-configuration), and {@code cycles.spring-ai.enabled} is true (default).
 *
 * <p>{@link AutoConfigureAfter} guarantees Spring evaluates this auto-config *after*
 * {@link CyclesAutoConfiguration} has run, so the {@link ConditionalOnBean} check
 * against {@link CyclesClient} sees the bean that the SDK registers. Without this
 * ordering hint, auto-config evaluation order is non-deterministic and the integration
 * could silently fail to wire on some classpath orderings.
 *
 * <p>The main beans:
 * <ul>
 *   <li>{@link CyclesBudgetAdvisor} and {@link CyclesBudgetStreamAdvisor} — the call and
 *       stream advisors.</li>
 *   <li>{@link ChatClientCustomizer} — applies both advisors to the auto-configured
 *       {@link ChatClient.Builder} via {@code builder.defaultAdvisors(...)}. Spring AI's
 *       {@code ChatClientAutoConfiguration} discovers customizer beans and invokes them
 *       on the builder it creates, which is how the advisors actually get attached to every
 *       {@code ChatClient} produced from that builder. Registering only the advisor beans
 *       does NOT attach them — Spring AI does not auto-discover advisors.</li>
 *   <li>{@link CyclesToolGate} — wraps the tools the application chooses to gate.</li>
 *   <li>{@link CyclesChatClientObservationConvention} — adds Cycles tags to chat traces.</li>
 * </ul>
 */
@AutoConfiguration
@AutoConfigureAfter(CyclesAutoConfiguration.class)
@ConditionalOnClass({ ChatClient.class, ChatClientCustomizer.class })
@ConditionalOnBean(CyclesClient.class)
@ConditionalOnProperty(prefix = "cycles.spring-ai", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(CyclesSpringAiProperties.class)
public class CyclesSpringAiAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CyclesSpringAiAutoConfiguration.class);

    private static final String JTOKKIT_ENCODINGS_CLASS = "com.knuddels.jtokkit.Encodings";

    /** Default constructor used by Spring to instantiate the auto-configuration. */
    public CyclesSpringAiAutoConfiguration() {
        // Annotation-driven; nothing to initialize.
    }

    /**
     * Creates the Cycles budget advisor bean.
     *
     * <p>{@link ConditionalOnMissingBean} causes this auto-configured advisor to back off
     * when the application provides its own {@code CyclesBudgetAdvisor} bean — e.g. a
     * subclass with custom subject resolution. Standard Spring Boot auto-configuration
     * etiquette: defaults yield to user-provided beans.
     *
     * @param cyclesClient        the Cycles HTTP client.
     * @param cyclesProperties    SDK-level configuration (subject defaults).
     * @param springAiProperties  Spring AI integration configuration.
     * @return the budget-gating call advisor.
     */
    /**
     * Default {@link SubjectResolver} bean — reads tenant/workspace/app from
     * {@link CyclesProperties} on every call (v0.1.0 / v0.2.0 behavior).
     *
     * <p>Multi-tenant agents typically supply their own {@code SubjectResolver} bean
     * to route attribution per request (e.g. tenant from an authenticated principal,
     * a request header, or a thread-local). {@link ConditionalOnMissingBean} backs
     * this default off when a user bean is registered.
     *
     * @param cyclesProperties SDK-level configuration carrying the subject defaults.
     * @return the default property-derived resolver.
     */
    @Bean
    @ConditionalOnMissingBean
    public SubjectResolver cyclesSubjectResolver(CyclesProperties cyclesProperties) {
        return new PropertiesSubjectResolver(cyclesProperties);
    }

    /**
     * Default {@link PromptTokenEstimator} bean.
     *
     * <p>Resolution order:
     * <ol>
     *   <li>If {@code cycles.spring-ai.token-estimator-encoding} is set AND jtokkit
     *       is on the classpath, register a {@link JtokkitPromptTokenEstimator} with
     *       the configured encoding — real BPE tokenization, significantly more
     *       accurate than the chars/4 heuristic.</li>
     *   <li>If the property is set BUT jtokkit isn't on the classpath: log a WARN
     *       at startup and fall back to {@link CharsPerTokenEstimator} (the chars/4
     *       heuristic). Users see this immediately at boot rather than getting
     *       silently-wrong estimates at first call.</li>
     *   <li>Otherwise: register {@link CharsPerTokenEstimator} (v0.2.0 default).</li>
     * </ol>
     *
     * <p>{@link ConditionalOnMissingBean} backs this off when a user-provided
     * {@code PromptTokenEstimator} bean is registered.
     *
     * @param springAiProperties Spring AI integration configuration.
     * @return the resolved estimator.
     */
    @Bean
    @ConditionalOnMissingBean
    public PromptTokenEstimator cyclesPromptTokenEstimator(CyclesSpringAiProperties springAiProperties) {
        boolean jtokkitOnClasspath = ClassUtils.isPresent(
                JTOKKIT_ENCODINGS_CLASS, getClass().getClassLoader());
        return resolvePromptTokenEstimator(springAiProperties, jtokkitOnClasspath);
    }

    /**
     * Resolves the {@link PromptTokenEstimator} bean based on configuration and
     * classpath presence. <strong>Internal API.</strong> Public so unit tests in
     * sibling packages can exercise the jtokkit-absent fallback branch without
     * classloader manipulation; not intended for direct user invocation. Signature
     * may change between minor releases.
     *
     * @param springAiProperties Spring AI integration configuration.
     * @param jtokkitOnClasspath true when {@code com.knuddels.jtokkit.Encodings} is
     *                           available; pass false from tests to exercise the
     *                           fallback path.
     * @return the resolved estimator: {@link CharsPerTokenEstimator} when encoding
     *         property is unset/blank or jtokkit isn't available;
     *         {@link JtokkitPromptTokenEstimator} otherwise.
     */
    public static PromptTokenEstimator resolvePromptTokenEstimator(CyclesSpringAiProperties springAiProperties,
                                                                    boolean jtokkitOnClasspath) {
        String encoding = springAiProperties.getTokenEstimatorEncoding();
        if (encoding == null || encoding.isBlank()) {
            return new CharsPerTokenEstimator();
        }
        if (!jtokkitOnClasspath) {
            log.warn("cycles.spring-ai.token-estimator-encoding is set to '{}' but jtokkit "
                    + "is not on the classpath. Add com.knuddels:jtokkit:1.1.0 (or supply "
                    + "your own PromptTokenEstimator bean) to enable real BPE tokenization. "
                    + "Falling back to the chars/4 heuristic for now.", encoding);
            return new CharsPerTokenEstimator();
        }
        return new JtokkitPromptTokenEstimator(encoding);
    }

    /**
     * Durable commit-retry engine — fallback registration for contexts where the
     * underlying {@code cycles-client-java-spring} auto-configuration (which registers
     * the same engine) is not active, e.g. when the application supplies its own
     * {@link CyclesClient} bean with {@link CyclesAutoConfiguration} excluded.
     *
     * <p>{@link ConditionalOnMissingBean} means the SDK's own engine bean (registered
     * first thanks to {@link AutoConfigureAfter}) always wins, so chat advisors, tool
     * callbacks, and {@code @Cycles}-annotated methods all share ONE engine (single
     * journal identity, single retry thread). Registered as a Spring bean so the
     * engine's {@code DisposableBean} flush runs on context shutdown; pending work
     * that outlives the flush timeout stays journaled ({@code cycles.journal.*}) and
     * replays on the next run.
     *
     * @param cyclesClient     the Cycles HTTP client.
     * @param cyclesProperties SDK-level configuration (retry, journal, identity).
     * @return the durable journal-backed commit retry engine.
     */
    @Bean
    @ConditionalOnMissingBean
    public CommitRetryEngine cyclesCommitRetryEngine(CyclesClient cyclesClient,
                                                     CyclesProperties cyclesProperties) {
        return new JournaledCommitRetryEngine(cyclesClient, cyclesProperties);
    }

    /**
     * Creates the Cycles non-streaming budget advisor bean.
     *
     * <p>{@link ConditionalOnMissingBean} causes this auto-configured advisor to back off
     * when the application provides its own {@code CyclesBudgetAdvisor} bean — e.g. a
     * subclass with custom reserve/commit semantics. Standard Spring Boot
     * auto-configuration etiquette: defaults yield to user-provided beans.
     *
     * @param cyclesClient        the Cycles HTTP client.
     * @param cyclesProperties    SDK-level configuration.
     * @param springAiProperties  Spring AI integration configuration.
     * @param subjectResolver     resolves the Cycles subject per reservation.
     * @param tokenEstimator      estimates prompt tokens for prompt-based reservation sizing.
     * @param retryEngine         durable retry engine that owns failed commits.
     * @return the budget-gating call advisor.
     */
    @Bean
    @ConditionalOnMissingBean
    public CyclesBudgetAdvisor cyclesBudgetAdvisor(CyclesClient cyclesClient,
                                                   CyclesProperties cyclesProperties,
                                                   CyclesSpringAiProperties springAiProperties,
                                                   SubjectResolver subjectResolver,
                                                   PromptTokenEstimator tokenEstimator,
                                                   CommitRetryEngine retryEngine) {
        return new CyclesBudgetAdvisor(cyclesClient, cyclesProperties, springAiProperties,
                subjectResolver, tokenEstimator, retryEngine);
    }

    /**
     * Creates the Cycles streaming budget advisor bean.
     *
     * <p>Companion to {@link #cyclesBudgetAdvisor} that handles streaming
     * {@code chatClient.prompt(...).stream()} invocations. Same conditional-on-missing
     * semantics — user-provided beans take precedence.
     *
     * @param cyclesClient        the Cycles HTTP client.
     * @param cyclesProperties    SDK-level configuration.
     * @param springAiProperties  Spring AI integration configuration.
     * @param subjectResolver     resolves the Cycles subject per reservation.
     * @param tokenEstimator      estimates prompt tokens for prompt-based reservation sizing.
     * @param retryEngine         durable retry engine that owns failed commits.
     * @return the streaming budget-gating advisor.
     */
    @Bean
    @ConditionalOnMissingBean
    public CyclesBudgetStreamAdvisor cyclesBudgetStreamAdvisor(CyclesClient cyclesClient,
                                                               CyclesProperties cyclesProperties,
                                                               CyclesSpringAiProperties springAiProperties,
                                                               SubjectResolver subjectResolver,
                                                               PromptTokenEstimator tokenEstimator,
                                                               CommitRetryEngine retryEngine) {
        return new CyclesBudgetStreamAdvisor(cyclesClient, cyclesProperties, springAiProperties,
                subjectResolver, tokenEstimator, retryEngine);
    }

    /**
     * Registers both advisors on the auto-configured {@link ChatClient.Builder}.
     *
     * <p>Spring AI applies all {@link ChatClientCustomizer} beans to the builder it
     * creates; this customizer calls {@code defaultAdvisors(...)} with both the call
     * and stream advisors, so every {@code ChatClient} built from the auto-configured
     * builder gates both non-streaming ({@code .call()}) and streaming ({@code .stream()})
     * invocations through Cycles.
     *
     * <p>{@link ConditionalOnMissingBean} is keyed by <em>name</em> (not type) here:
     * other Spring AI customizers in the context (chat memory, prompt augmentation, etc.)
     * are additive, so we must NOT back off just because some other ChatClientCustomizer
     * exists. A user replacing the Cycles attachment specifically can override this bean
     * by declaring their own bean with the name {@code cyclesChatClientCustomizer}.
     *
     * @param callAdvisor   the non-streaming budget advisor.
     * @param streamAdvisor the streaming budget advisor.
     * @return a customizer that attaches both advisors as defaults on every ChatClient.
     */
    @Bean
    @ConditionalOnMissingBean(name = "cyclesChatClientCustomizer")
    public ChatClientCustomizer cyclesChatClientCustomizer(CyclesBudgetAdvisor callAdvisor,
                                                           CyclesBudgetStreamAdvisor streamAdvisor) {
        return builder -> builder.defaultAdvisors(callAdvisor, streamAdvisor);
    }

    /**
     * Tool-callback gate factory bean. Lets users opt into Cycles gating on tool
     * invocations by calling {@code cyclesToolGate.wrap(myTool)} where they construct
     * their tools.
     *
     * <p>Unlike the chat advisors, tool gating is not auto-applied — Spring AI does not
     * provide a hook to intercept every tool registration, so users explicitly choose
     * which tools to gate.
     *
     * @param cyclesClient       the Cycles HTTP client.
     * @param cyclesProperties   SDK-level configuration.
     * @param springAiProperties Spring AI integration configuration.
     * @param subjectResolver    resolves the Cycles subject for each tool reservation.
     *                           Invoked with {@code null} for the {@code ChatClientRequest}
     *                           parameter because tool callbacks don't carry one.
     * @param retryEngine        durable retry engine that owns failed tool commits.
     * @return the tool gate factory.
     */
    @Bean
    @ConditionalOnMissingBean
    public CyclesToolGate cyclesToolGate(CyclesClient cyclesClient,
                                         CyclesProperties cyclesProperties,
                                         CyclesSpringAiProperties springAiProperties,
                                         SubjectResolver subjectResolver,
                                         CommitRetryEngine retryEngine) {
        return new CyclesToolGate(cyclesClient, cyclesProperties, springAiProperties,
                subjectResolver, retryEngine);
    }

    /**
     * Cycles-aware observation convention bean for chat-client traces. Adds
     * low-cardinality attribution tags (tenant, workspace, app, action kind/name)
     * to Spring AI ChatClient observations. Spring AI attaches it to the
     * auto-configured ChatClient.Builder when it is the only or the primary
     * {@code ChatClientObservationConvention} bean. To leave these tags off, provide
     * another convention as a {@code @Primary} bean.
     *
     * @param cyclesProperties   SDK-level configuration.
     * @param springAiProperties Spring AI integration configuration.
     * @return the convention bean.
     */
    @Bean
    @ConditionalOnMissingBean
    public CyclesChatClientObservationConvention cyclesChatClientObservationConvention(
            CyclesProperties cyclesProperties,
            CyclesSpringAiProperties springAiProperties) {
        return new CyclesChatClientObservationConvention(cyclesProperties, springAiProperties);
    }
}
