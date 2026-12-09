package com.myhealthinsure.adapter.llm;

import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import java.time.Duration;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spring AI implementation of the {@link CoverageLanguageModel} port.
 *
 * <p>Prompts are sent as ready-made messages, never as templates, so braces in user text or graph
 * records can't break rendering. LLM output is untrusted: structured output is parsed into a typed
 * record before it leaves this class. Timeouts and retries are configured on the underlying chat
 * model.
 *
 * <p>Each step can run with lighter options (such as a lower reasoning effort) for speed. Answer
 * writing comes after routing, so its options can't change which source answers. Extraction's
 * terms decide what the graph is searched for; it runs only for questions that name nothing the
 * graph knows, which matching finds without the model.
 */
public final class SpringAiCoverageLanguageModel implements CoverageLanguageModel {

    /** The version of the prompts answers are written from. */
    public static final String PROMPT_VERSION = CoveragePrompts.VERSION;


    private static final Logger log = LoggerFactory.getLogger(SpringAiCoverageLanguageModel.class);

    /** What the model replies, instead of an answer, when no graph record fits the question. */
    public static final String NO_APPLICABLE_RULE = "NO_APPLICABLE_RULE";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChatClient chat;
    private final Supplier<? extends ChatOptions.Builder<?>> extractOptions;
    private final Supplier<? extends ChatOptions.Builder<?>> answerOptions;
    private final Duration streamTimeout;

    /** How long a streamed answer may go without new text before it fails. */
    public static final Duration DEFAULT_STREAM_TIMEOUT = Duration.ofSeconds(60);

    public SpringAiCoverageLanguageModel(ChatClient chat) {
        this(chat, null, null);
    }

    public SpringAiCoverageLanguageModel(
            ChatClient chat, Supplier<? extends ChatOptions.Builder<?>> answerOptions) {
        this(chat, null, answerOptions);
    }

    /**
     * @param extractOptions options for term extraction, as a fresh builder per call; {@code null}
     *     keeps the model's defaults
     * @param answerOptions the same for answer writing
     */
    public SpringAiCoverageLanguageModel(
            ChatClient chat,
            Supplier<? extends ChatOptions.Builder<?>> extractOptions,
            Supplier<? extends ChatOptions.Builder<?>> answerOptions) {
        this(chat, extractOptions, answerOptions, DEFAULT_STREAM_TIMEOUT);
    }

    /** @param streamTimeout how long a streamed answer may go without new text before it fails */
    public SpringAiCoverageLanguageModel(
            ChatClient chat,
            Supplier<? extends ChatOptions.Builder<?>> extractOptions,
            Supplier<? extends ChatOptions.Builder<?>> answerOptions,
            Duration streamTimeout) {
        this.chat = chat;
        this.extractOptions = extractOptions;
        this.answerOptions = answerOptions;
        this.streamTimeout = streamTimeout;
    }

    @Override
    public ClinicalTerms extractTerms(String question) {
        long started = System.nanoTime();
        AnthemSbcStructuredTerms parsed;
        try {
            parsed = prompt(false)
                    .messages(new SystemMessage(CoveragePrompts.EXTRACTION_SYSTEM), new UserMessage(question))
                    .call()
                    .entity(AnthemSbcStructuredTerms.class);
        } catch (JacksonException e) {
            log.atWarn().log("Term extraction returned malformed output; searching without terms");
            return ClinicalTerms.none();
        }
        logCall("extract_terms", started);
        if (parsed == null) {
            return ClinicalTerms.none();
        }
        return new ClinicalTerms(
                parsed.extractedSymptoms(), parsed.standardSbcBenefits(), parsed.validPlanYears());
    }

    @Override
    public Optional<String> answerFromGraph(String question, List<Map<String, Object>> records) {
        String answer = complete(
                "answer_from_graph",
                true,
                CoveragePrompts.GRAPH_ANSWER_SYSTEM,
                CoveragePrompts.GRAPH_ANSWER_USER.formatted(question, recordsJson(records)));
        // The reply must open with the marker: an answer that merely mentions it is still an answer.
        if (answer.strip().startsWith(NO_APPLICABLE_RULE)) {
            log.atInfo().log("Graph records don't apply to the question");
            return Optional.empty();
        }
        return Optional.of(MarkerGate.withoutClosingMarker(answer, NO_APPLICABLE_RULE));
    }

    @Override
    public Optional<String> answerFromGraph(
            String question, List<Map<String, Object>> records, AnswerTokens tokens) {
        if (tokens == AnswerTokens.NONE) {
            return answerFromGraph(question, records);
        }
        MarkerGate gate = new MarkerGate(NO_APPLICABLE_RULE, tokens);
        String answer = stream(
                "answer_from_graph",
                CoveragePrompts.GRAPH_ANSWER_SYSTEM,
                CoveragePrompts.GRAPH_ANSWER_USER.formatted(question, recordsJson(records)),
                gate::accept);
        gate.finish();
        if (gate.declined()) {
            log.atInfo().log("Graph records don't apply to the question");
            return Optional.empty();
        }
        return Optional.of(MarkerGate.withoutClosingMarker(answer, NO_APPLICABLE_RULE));
    }

    @Override
    public String answerFromHandbook(String question, String handbookContext, AnswerTokens tokens) {
        if (tokens == AnswerTokens.NONE) {
            return answerFromHandbook(question, handbookContext);
        }
        return stream(
                "answer_from_handbook",
                CoveragePrompts.HANDBOOK_ANSWER_SYSTEM,
                CoveragePrompts.HANDBOOK_ANSWER_USER.formatted(question, handbookContext),
                tokens::accept);
    }

    @Override
    public String answerFromHandbook(String question, String handbookContext) {
        return complete(
                "answer_from_handbook",
                true,
                CoveragePrompts.HANDBOOK_ANSWER_SYSTEM,
                CoveragePrompts.HANDBOOK_ANSWER_USER.formatted(question, handbookContext));
    }

    /** The records as the model reads them; dates are ISO strings. */
    static String recordsJson(List<Map<String, Object>> records) {
        return JSON.writeValueAsString(records);
    }

    private ChatClient.ChatClientRequestSpec prompt(boolean answerStep) {
        ChatClient.ChatClientRequestSpec spec = chat.prompt();
        Supplier<? extends ChatOptions.Builder<?>> options = answerStep ? answerOptions : extractOptions;
        return options != null ? spec.options(options.get()) : spec;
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

    /**
     * Streams an answer step, handing each piece of text to {@code onText}, and returns the whole
     * answer. Fails if no new text arrives within the stream timeout.
     */
    private String stream(String step, String system, String user, AnswerTokens onText) {
        long started = System.nanoTime();
        StringBuilder answer = new StringBuilder();
        prompt(true)
                .messages(new SystemMessage(system), new UserMessage(user))
                .stream()
                .content()
                .timeout(streamTimeout)
                .doOnNext(piece -> {
                    answer.append(piece);
                    onText.accept(piece);
                })
                .blockLast();
        logCall(step, started);
        return answer.toString();
    }

    private static void logCall(String step, long startedNanos) {
        log.atInfo()
                .addKeyValue("step", step)
                .addKeyValue("duration_ms", (System.nanoTime() - startedNanos) / 1_000_000)
                .log("LLM call completed");
    }
}
