package com.myhealthinsure.entrypoint.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.OpenAiChatOptions;

class CoverageWiringTest {

    static OpenAiChatOptions answerOptions(String effort, String verbosity) {
        var supplier = CoverageWiring.answerOptions(new AppProperties.Llm(effort, verbosity, null, null));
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
    void extractionGetsItsOwnReasoningEffort() {
        var options = (OpenAiChatOptions) CoverageWiring
                .extractOptions(new AppProperties.Llm("high", "low", "low", null)).get().build();

        assertThat(options.getReasoningEffort()).isEqualTo("low");
        assertThat(options.getVerbosity()).isNull();
        assertThat(CoverageWiring.extractOptions(new AppProperties.Llm("low", "low", " ", null))).isNull();
        assertThat(CoverageWiring.extractOptions(null)).isNull();
    }

    @Test
    void noSettingsMeansNoAnswerOptions() {
        assertThat(CoverageWiring.answerOptions(new AppProperties.Llm("", null, null, null))).isNull();
        assertThat(CoverageWiring.answerOptions(null)).isNull();
    }
}
