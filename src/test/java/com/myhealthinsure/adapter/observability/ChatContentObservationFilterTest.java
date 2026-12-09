package com.myhealthinsure.adapter.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;

class ChatContentObservationFilterTest {

    final ChatContentObservationFilter filter = new ChatContentObservationFilter();

    ChatModelObservationContext call() {
        return ChatModelObservationContext.builder()
                .prompt(new Prompt(List.of(new SystemMessage("Answer from {records}"), new UserMessage("MRI?"))))
                .provider("openai")
                .build();
    }

    @Test
    void theMessagesAndTheReplyBecomeTheGenerationsInputAndOutput() {
        ChatModelObservationContext context = call();
        context.setResponse(new ChatResponse(List.of(new Generation(new AssistantMessage("Yes, 25% coinsurance")))));

        filter.map(context);

        assertThat(context.getHighCardinalityKeyValue(LangfuseAttributes.INPUT).getValue())
                .isEqualTo("[{\"role\":\"system\",\"content\":\"Answer from {records}\"},"
                        + "{\"role\":\"user\",\"content\":\"MRI?\"}]");
        assertThat(context.getHighCardinalityKeyValue(LangfuseAttributes.OUTPUT).getValue())
                .isEqualTo("Yes, 25% coinsurance");
    }

    @Test
    void aCallWithoutAReplyHasOnlyAnInput() {
        ChatModelObservationContext context = call();

        filter.map(context);

        assertThat(context.getHighCardinalityKeyValue(LangfuseAttributes.INPUT)).isNotNull();
        assertThat(context.getHighCardinalityKeyValue(LangfuseAttributes.OUTPUT)).isNull();
    }

    @Test
    void otherObservationsAreLeftAlone() {
        Observation.Context context = new Observation.Context();

        filter.map(context);

        assertThat(context.getHighCardinalityKeyValues()).isEmpty();
    }
}
