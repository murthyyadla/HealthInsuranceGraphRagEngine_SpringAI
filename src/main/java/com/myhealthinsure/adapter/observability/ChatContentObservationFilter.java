package com.myhealthinsure.adapter.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Puts each model call's messages and reply on its span, where Langfuse shows them as the
 * generation's input and output. Register only when content capture is on: they hold
 * protected health information, and {@link ContentRedactingSpanExporter} keeps them from
 * every exporter not cleared to receive them.
 */
public final class ChatContentObservationFilter implements ObservationFilter {

    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public Observation.Context map(Observation.Context context) {
        if (!(context instanceof ChatModelObservationContext chat)) {
            return context;
        }
        List<Map<String, String>> messages = chat.getRequest().getInstructions().stream()
                .map(ChatContentObservationFilter::message)
                .toList();
        context.addHighCardinalityKeyValue(
                io.micrometer.common.KeyValue.of(LangfuseAttributes.INPUT, json.writeValueAsString(messages)));
        ChatResponse response = chat.getResponse();
        if (response != null) {
            String reply = response.getResults().stream()
                    .map(Generation::getOutput)
                    .map(Message::getText)
                    .filter(text -> text != null)
                    .collect(Collectors.joining("\n"));
            context.addHighCardinalityKeyValue(io.micrometer.common.KeyValue.of(LangfuseAttributes.OUTPUT, reply));
        }
        return context;
    }

    private static Map<String, String> message(Message message) {
        String text = message.getText();
        // Not Map.of: its order changes from run to run, and these are read in Langfuse as written.
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("role", message.getMessageType().getValue());
        fields.put("content", text == null ? "" : text);
        return fields;
    }
}
