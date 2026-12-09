package com.myhealthinsure.entrypoint.wiring;

import com.myhealthinsure.adapter.fhir.FhirMemberHealthRecord;
import com.myhealthinsure.adapter.observability.MicrometerFlowTracer;
import com.myhealthinsure.adapter.llm.SpringAiCoverageLanguageModel;
import com.myhealthinsure.adapter.neo4j.Neo4jDrivers;
import com.myhealthinsure.adapter.neo4j.Neo4jGraphStore;
import com.myhealthinsure.adapter.neo4j.OntologyPlanCalendar;
import com.myhealthinsure.adapter.neo4j.OntologyTermMatcher;
import com.myhealthinsure.adapter.postgres.JdbcAnswerAuditLog;
import com.myhealthinsure.adapter.postgres.PostgresConversations;
import com.myhealthinsure.adapter.vectorstore.ChromaHandbookIndex;
import com.myhealthinsure.adapter.vectorstore.ChromaStores;
import com.myhealthinsure.adapter.vectorstore.VectorStoreHandbookRetriever;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.domain.port.AnswerAuditLog;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.service.ConversationStore;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.service.agent.CoverageState;
import com.myhealthinsure.service.agent.FlowPorts;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.context.annotation.Configuration;

/** Composition root: wires production adapters into the coverage inquiry service. */
@Configuration
@ConditionalOnWebApplication
public class CoverageWiring {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CoverageWiring.class);

    /** One clock decides "today" for the graph lookup and the current plan year for the flow. */
    private static final Clock CLOCK = Clock.systemDefaultZone();

    /** The bean name of the executor streamed answers run on. */
    public static final String CHAT_STREAM_EXECUTOR = "chatStreamExecutor";

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(GraphStore.class)
    Neo4jGraphStore graphStore(AppProperties properties) {
        AppProperties.Neo4j neo4j = properties.neo4j();
        return new Neo4jGraphStore(
                Neo4jDrivers.connect(
                        neo4j.uri(), neo4j.user(), neo4j.password(), neo4j.connectionTimeout()),
                neo4j.queryTimeout(),
                CLOCK);
    }


    @Bean
    @ConditionalOnMissingBean(HandbookRetriever.class)
    HandbookRetriever handbookRetriever(AppProperties properties, EmbeddingModel embeddings) {
        AppProperties.Handbook handbook = properties.handbook();
        ChromaHandbookIndex index = new ChromaHandbookIndex(
                ChromaStores.api(handbook.chromaUrl(), handbook.timeout()),
                embeddings,
                handbook.tenant(),
                handbook.database(),
                handbook.collection());
        return new VectorStoreHandbookRetriever(index, handbook.topK());
    }

    @Bean
    @ConditionalOnMissingBean(CoverageLanguageModel.class)
    CoverageLanguageModel coverageLanguageModel(
            ChatClient.Builder chatClientBuilder, AppProperties properties) {
        AppProperties.Llm llm = properties.llm();
        Duration streamTimeout = llm == null || llm.streamTimeout() == null
                ? SpringAiCoverageLanguageModel.DEFAULT_STREAM_TIMEOUT
                : llm.streamTimeout();
        return new SpringAiCoverageLanguageModel(
                chatClientBuilder.build(), extractOptions(llm), answerOptions(llm), streamTimeout);
    }

    /**
     * Runs streamed answers (POST /api/v1/chat/stream) off the request thread. Each holds a thread
     * while the model writes, so the pool bounds how many stream at once; past the queue, a stream
     * is refused with an error event rather than waiting.
     */
    @Bean(name = CHAT_STREAM_EXECUTOR)
    ThreadPoolTaskExecutor chatStreamExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("chat-stream-");
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(32);
        executor.setQueueCapacity(64);
        // Streamed answers continue the request's trace on the pool's threads.
        executor.setTaskDecorator(new ContextPropagatingTaskDecorator());
        return executor;
    }

    /** OpenAI options for term extraction, or {@code null} when its effort is left blank. */
    static Supplier<ChatOptions.Builder<?>> extractOptions(AppProperties.Llm llm) {
        String effort = llm == null ? null : blankToNull(llm.extractReasoningEffort());
        if (effort == null) {
            return null;
        }
        return () -> OpenAiChatOptions.builder().reasoningEffort(effort);
    }

    /** OpenAI options for answer writing, or {@code null} when every setting is left blank. */
    static Supplier<ChatOptions.Builder<?>> answerOptions(AppProperties.Llm llm) {
        String effort = llm == null ? null : blankToNull(llm.answerReasoningEffort());
        String verbosity = llm == null ? null : blankToNull(llm.answerVerbosity());
        if (effort == null && verbosity == null) {
            return null;
        }
        return () -> {
            OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder();
            if (effort != null) {
                builder.reasoningEffort(effort);
            }
            if (verbosity != null) {
                builder.verbosity(verbosity);
            }
            return builder;
        };
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** The member's health record on FHIR, or {@link MemberHealthRecord#NONE} when unconfigured. */
    @Bean
    @ConditionalOnMissingBean(MemberHealthRecord.class)
    MemberHealthRecord memberHealthRecord(AppProperties properties, ObjectProvider<ObservationRegistry> observations) {
        AppProperties.Fhir fhir = properties.fhir();
        if (fhir == null || !fhir.enabled()) {
            return MemberHealthRecord.NONE;
        }
        return new FhirMemberHealthRecord(
                fhir.baseUrl(), fhir.memberIdentifierSystem(), fhir.timeout(), observations(observations));
    }

    /** The Postgres store, when configured; closed with the application. */
    @Bean(destroyMethod = "close")
    @ConditionalOnExpression("!'${app.conversations.jdbc-url:}'.isBlank()")
    PostgresConversations postgresConversations(AppProperties properties) {
        AppProperties.Conversations conversations = properties.conversations();
        return PostgresConversations.connect(
                conversations.jdbcUrl(),
                conversations.user(),
                conversations.password(),
                conversations.timeout(),
                CoverageState.serializer());
    }

    /** Where paused flows are kept: Postgres when configured, otherwise this process's memory. */
    @Bean
    @ConditionalOnMissingBean(ConversationStore.class)
    ConversationStore conversationStore(ObjectProvider<PostgresConversations> postgres) {
        PostgresConversations store = postgres.getIfAvailable();
        if (store == null) {
            log.atWarn().log("Paused conversations kept in memory: a restart loses them (set CONVERSATIONS_JDBC_URL)");
            return ConversationStore.inMemory();
        }
        return new ConversationStore(store.checkpoints(), store.paused());
    }

    /**
     * Every answer kept in the answer_audit table, in the conversation database; without one,
     * nothing is kept.
     */
    @Bean
    @ConditionalOnMissingBean(AnswerAuditLog.class)
    AnswerAuditLog answerAuditLog(
            ObjectProvider<PostgresConversations> postgres,
            AppProperties properties,
            ObjectProvider<Tracer> tracer,
            @Value("${spring.ai.openai.chat.options.model:unknown}") String model) {
        PostgresConversations store = postgres.getIfAvailable();
        if (store == null) {
            log.atWarn().log("Answers are not audited: no database (set CONVERSATIONS_JDBC_URL)");
            return AnswerAuditLog.NONE;
        }
        int timeoutSeconds = (int) Math.max(1, properties.conversations().timeout().toSeconds());
        return new JdbcAnswerAuditLog(
                        store.dataSource(),
                        timeoutSeconds,
                        model,
                        SpringAiCoverageLanguageModel.PROMPT_VERSION,
                        () -> currentTraceId(tracer.getIfAvailable()))
                .createTable();
    }

    /** The current trace's id, or null outside a trace. */
    static String currentTraceId(Tracer tracer) {
        if (tracer == null || tracer.currentSpan() == null) {
            return null;
        }
        return tracer.currentSpan().context().traceId();
    }

    /**
     * Whether spans record member text: only when Langfuse or LangSmith is on with capture asked for.
     * Each exporter not cleared for it removes it before sending ({@link LlmObservabilityWiring}).
     */
    static boolean captureContent(AppProperties properties) {
        AppProperties.Langfuse langfuse = properties.langfuse();
        AppProperties.Langsmith langsmith = properties.langsmith();
        return (langfuse != null && langfuse.receivesContent())
                || (langsmith != null && langsmith.receivesContent());
    }

    private static ObservationRegistry observations(ObjectProvider<ObservationRegistry> observations) {
        return observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    }

    @Bean
    CoverageInquiryService coverageInquiryService(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            MemberHealthRecord memberRecord,
            ConversationStore conversations,
            AnswerAuditLog audit,
            ObjectProvider<ObservationRegistry> observations,
            AppProperties properties) {
        FlowPorts ports = new FlowPorts(
                llm,
                graphStore,
                retriever,
                new OntologyTermMatcher(),
                new OntologyPlanCalendar(),
                memberRecord,
                CLOCK,
                new MicrometerFlowTracer(observations(observations), captureContent(properties)));
        return CoverageInquiryService.build(ports, conversations, audit);
    }
}
