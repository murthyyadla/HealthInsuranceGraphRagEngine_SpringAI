package com.myhealthinsure.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

/**
 * Spring AI chat-model stand-in, used to drive the real Spring AI adapter.
 *
 * <ul>
 *   <li>A term-extraction prompt gets the configured symptoms/benefits back as JSON.
 *   <li>Any other prompt is answer synthesis: the reply echoes the prompt, so a test can see
 *       which source (graph records or handbook text) the answer was built from.
 * </ul>
 */
public class FakeChatModel implements ChatModel {

    private final List<String> symptoms;
    private final List<String> benefits;
    public final List<String> synthesisPrompts = new ArrayList<>();
    /** When set, the reply to graph-answer prompts (e.g. the "no applicable rule" marker). */
    public String graphAnswerReply;
    /** The options each kind of call arrived with: "extract" or "synthesis". */
    public final Map<String, ChatOptions> optionsByKind = new LinkedHashMap<>();

    public FakeChatModel(List<String> symptoms, List<String> benefits) {
        this.symptoms = symptoms;
        this.benefits = benefits;
    }

    public FakeChatModel() {
        this(List.of("meniscus tear"), List.of("Imaging"));
    }

    /**
     * Like the production OpenAI model: ChatClient starts every call from these options and layers
     * per-call options on top, so OpenAI-specific settings survive the merge as they do there.
     */
    @Override
    public ChatOptions getOptions() {
        return OpenAiChatOptions.builder().model(DEFAULT_MODEL).build();
    }

    public static final String DEFAULT_MODEL = "gpt-5-mini";

    @Override
    public ChatResponse call(Prompt prompt) {
        String text = prompt.getContents();
        String reply;
        if (text.contains("extract clinical terms")) {
            optionsByKind.put("extract", prompt.getOptions());
            reply = "{\"extracted_symptoms\": %s, \"standard_sbc_benefits\": %s}"
                    .formatted(json(symptoms), json(benefits));
        } else {
            optionsByKind.put("synthesis", prompt.getOptions());
            synthesisPrompts.add(text);
            reply = graphAnswerReply != null && text.contains("Graph Payload:")
                    ? graphAnswerReply
                    : "ANSWER built from: " + text;
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
    }

    private static String json(List<String> values) {
        return values.stream().map(v -> "\"" + v + "\"").collect(Collectors.joining(", ", "[", "]"));
    }
}
