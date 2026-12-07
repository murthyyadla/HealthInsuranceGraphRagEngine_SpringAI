package com.myhealthinsure.entrypoint.wiring;

import com.myhealthinsure.adapter.llm.SpringAiCoverageLanguageModel;
import com.myhealthinsure.adapter.neo4j.Neo4jDrivers;
import com.myhealthinsure.adapter.neo4j.Neo4jGraphStore;
import com.myhealthinsure.adapter.vectorstore.ChromaHandbookIndex;
import com.myhealthinsure.adapter.vectorstore.ChromaStores;
import com.myhealthinsure.adapter.vectorstore.VectorStoreHandbookRetriever;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.service.CoverageInquiryService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import java.util.function.Supplier;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Composition root: wires production adapters into the coverage inquiry service. */
@Configuration
@ConditionalOnWebApplication
public class CoverageWiring {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(GraphStore.class)
    Neo4jGraphStore graphStore(AppProperties properties) {
        AppProperties.Neo4j neo4j = properties.neo4j();
        return new Neo4jGraphStore(
                Neo4jDrivers.connect(
                        neo4j.uri(), neo4j.user(), neo4j.password(), neo4j.connectionTimeout()),
                neo4j.queryTimeout());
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
        return new SpringAiCoverageLanguageModel(
                chatClientBuilder.build(), answerOptions(properties.llm()));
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

    @Bean
    CoverageInquiryService coverageInquiryService(
            CoverageLanguageModel llm, GraphStore graphStore, HandbookRetriever retriever) {
        return CoverageInquiryService.build(llm, graphStore, retriever);
    }
}
