package com.myhealthinsure.adapter.llm;

import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Spring AI implementation of the {@link CoverageLanguageModel} port.
 *
 * <p>Prompts are sent as ready-made messages, never as templates, so braces in user text or graph
 * records can't break rendering. LLM output is untrusted: structured output is parsed into a typed
 * record before it leaves this class. Timeouts and retries are configured on the underlying chat
 * model.
 *
 * <p>Answer writing can run with lighter options (such as a lower reasoning effort) for speed: it
 * comes after routing, so it can't change which source answers. Term extraction keeps the model's
 * defaults, because its terms decide what the graph is searched for.
 */
public final class SpringAiCoverageLanguageModel implements CoverageLanguageModel {

    private static final Logger log = LoggerFactory.getLogger(SpringAiCoverageLanguageModel.class);

    /** What the model replies, instead of an answer, when no graph record fits the question. */
    public static final String NO_APPLICABLE_RULE = "NO_APPLICABLE_RULE";

    private final ChatClient chat;
    private final Supplier<? extends ChatOptions.Builder<?>> answerOptions;

    public SpringAiCoverageLanguageModel(ChatClient chat) {
        this(chat, null);
    }

    /**
     * @param answerOptions options for answer writing, as a fresh builder per call; {@code null}
     *     keeps the model's defaults for every step
     */
    public SpringAiCoverageLanguageModel(
            ChatClient chat, Supplier<? extends ChatOptions.Builder<?>> answerOptions) {
        this.chat = chat;
        this.answerOptions = answerOptions;
    }

    @Override
    public ClinicalTerms extractTerms(String question) {
        long started = System.nanoTime();
        AnthemSbcStructuredTerms parsed = prompt(false)
                .messages(new SystemMessage(CoveragePrompts.EXTRACTION_SYSTEM), new UserMessage(question))
                .call()
                .entity(AnthemSbcStructuredTerms.class);
        logCall("extract_terms", started);
        if (parsed == null) {
            return ClinicalTerms.none();
        }
        return new ClinicalTerms(parsed.extractedSymptoms(), parsed.standardSbcBenefits());
    }

    @Override
    public Optional<String> answerFromGraph(String question, List<Map<String, Object>> records) {
        String answer = complete(
                "answer_from_graph",
                true,
                CoveragePrompts.GRAPH_ANSWER_SYSTEM,
                CoveragePrompts.GRAPH_ANSWER_USER.formatted(question, records));
        // The reply must open with the marker: an answer that merely mentions it is still an answer.
        if (answer.strip().startsWith(NO_APPLICABLE_RULE)) {
            log.atInfo().log("Graph records don't apply to the question");
            return Optional.empty();
        }
        return Optional.of(answer);
    }

    @Override
    public String answerFromHandbook(String question, String handbookContext) {
        return complete(
                "answer_from_handbook",
                true,
                CoveragePrompts.HANDBOOK_ANSWER_SYSTEM,
                CoveragePrompts.HANDBOOK_ANSWER_USER.formatted(question, handbookContext));
    }

    private ChatClient.ChatClientRequestSpec prompt(boolean answerStep) {
        ChatClient.ChatClientRequestSpec spec = chat.prompt();
        return answerStep && answerOptions != null ? spec.options(answerOptions.get()) : spec;
    }

    private String complete(String step, boolean answerStep, String system, String user) {
        long started = System.nanoTime();
        String content = prompt(answerStep)
                .messages(new SystemMessage(system), new UserMessage(user))
                .call()
                .content();
        logCall(step, started);
        return content == null ? "" : content;
    }

    private static void logCall(String step, long startedNanos) {
        log.atInfo()
                .addKeyValue("step", step)
                .addKeyValue("duration_ms", (System.nanoTime() - startedNanos) / 1_000_000)
                .log("LLM call completed");
    }
}
