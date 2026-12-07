package com.myhealthinsure.entrypoint.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.OpenAiChatOptions;

class CoverageWiringTest {

    static OpenAiChatOptions answerOptions(String effort, String verbosity) {
        var supplier = CoverageWiring.answerOptions(new AppProperties.Llm(effort, verbosity));
        return supplier == null ? null : (OpenAiChatOptions) supplier.get().build();
    }

    @Test
    void answerStepGetsTheConfiguredEffortAndVerbosity() {
        OpenAiChatOptions options = answerOptions("low", "low");

        assertThat(options.getReasoningEffort()).isEqualTo("low");
        assertThat(options.getVerbosity()).isEqualTo("low");
    }

    @Test
    void blankSettingsAreLeftToTheModelDefault() {
        assertThat(answerOptions("low", " ").getVerbosity()).isNull();
        assertThat(answerOptions("", "low").getReasoningEffort()).isNull();
        assertThat(answerOptions("", "low").getVerbosity()).isEqualTo("low");
    }

    @Test
    void noSettingsMeansNoAnswerOptions() {
        assertThat(CoverageWiring.answerOptions(new AppProperties.Llm("", null))).isNull();
        assertThat(CoverageWiring.answerOptions(null)).isNull();
    }
}
