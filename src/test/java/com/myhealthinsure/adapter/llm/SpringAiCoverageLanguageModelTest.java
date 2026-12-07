package com.myhealthinsure.adapter.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.support.FakeChatModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;

class SpringAiCoverageLanguageModelTest {

    static SpringAiCoverageLanguageModel adapter(FakeChatModel model) {
        return new SpringAiCoverageLanguageModel(ChatClient.create(model));
    }

    @Test
    void answerStepsGetTheirOptionsAndTermExtractionKeepsTheModelDefaults() {
        var model = new FakeChatModel();
        var llm = new SpringAiCoverageLanguageModel(
                ChatClient.create(model), () -> OpenAiChatOptions.builder().reasoningEffort("low"));

        llm.extractTerms("Is a knee MRI covered?");
        llm.answerFromGraph("q", List.of(Map.of("rule", "R001")));
        llm.answerFromHandbook("q", "MRI: covered");

        assertThat(reasoningEffort(model, "synthesis")).isEqualTo("low");
        assertThat(reasoningEffort(model, "extract")).isNull();
        assertThat(model.optionsByKind.values())
                .allSatisfy(o -> assertThat(o.getModel()).isEqualTo(FakeChatModel.DEFAULT_MODEL));
    }

    @Test
    void withoutAnswerOptionsEveryStepKeepsTheModelDefaults() {
        var model = new FakeChatModel();
        var llm = adapter(model);

        llm.extractTerms("q");
        llm.answerFromHandbook("q", "ctx");

        assertThat(reasoningEffort(model, "extract")).isNull();
        assertThat(reasoningEffort(model, "synthesis")).isNull();
    }

    private static String reasoningEffort(FakeChatModel model, String kind) {
        return model.optionsByKind.get(kind) instanceof OpenAiChatOptions openAi
                ? openAi.getReasoningEffort()
                : null;
    }

    @Test
    void extractsStructuredTerms() {
        var model = new FakeChatModel(List.of("meniscus tear"), List.of("Imaging"));

        var terms = adapter(model).extractTerms("Is a knee MRI covered for a meniscus tear?");

        assertThat(terms.symptoms()).containsExactly("meniscus tear");
        assertThat(terms.benefits()).containsExactly("Imaging");
    }

    @Test
    void graphRecordsWithBracesReachThePromptVerbatim() {
        var model = new FakeChatModel();

        String answer = adapter(model).answerFromGraph(
                "Is it covered?", List.of(Map.of("rule", "{prior auth} $250"))).orElseThrow();

        assertThat(answer).contains("{prior auth} $250");
        assertThat(model.synthesisPrompts).singleElement().asString().contains("Graph Payload:");
    }

    @Test
    void handbookContextReachesThePrompt() {
        var model = new FakeChatModel();

        adapter(model).answerFromHandbook("q", "MRI: 20% coinsurance after deductible");

        assertThat(model.synthesisPrompts).singleElement().asString()
                .contains("Vector Context:\nMRI: 20% coinsurance after deductible");
    }

    @Test
    void graphAnswersAreToldToStayWithinTheMatchedConditionAndProcedure() {
        var model = new FakeChatModel();

        adapter(model).answerFromGraph("Is a shoulder MRI covered?", List.of(Map.of("procedure", "Knee MRI Scan")));

        assertThat(model.synthesisPrompts).singleElement().asString()
                .contains(CoveragePrompts.GRAPH_RECORD_SCOPE);
    }

    @Test
    void handbookAnswersAreNotGivenTheGraphScopeRule() {
        var model = new FakeChatModel();

        adapter(model).answerFromHandbook("q", "ctx");

        assertThat(model.synthesisPrompts).singleElement().asString()
                .doesNotContain(CoveragePrompts.GRAPH_RECORD_SCOPE);
    }

    @Test
    void graphAnswerIsEmptyWhenTheModelSaysNoRecordApplies() {
        var model = new FakeChatModel();
        for (String reply : List.of("NO_APPLICABLE_RULE", "  NO_APPLICABLE_RULE.\n")) {
            model.graphAnswerReply = reply;

            assertThat(adapter(model).answerFromGraph("Is a shoulder MRI covered?", List.of(Map.of("procedure", "Knee MRI Scan"))))
                    .as(reply)
                    .isEmpty();
        }
    }

    @Test
    void anAnswerThatOnlyMentionsTheMarkerIsStillAnAnswer() {
        var model = new FakeChatModel();
        model.graphAnswerReply = "For a knee MRI: prior authorization required. (Not NO_APPLICABLE_RULE.)";

        assertThat(adapter(model).answerFromGraph("Is a knee MRI covered?", List.of(Map.of("procedure", "Knee MRI Scan"))))
                .contains(model.graphAnswerReply);
    }

    @Test
    void graphAnswerPromptAsksForTheMarkerWhenNoRecordApplies() {
        var model = new FakeChatModel();

        adapter(model).answerFromGraph("q", List.of(Map.of("procedure", "Knee MRI Scan")));

        assertThat(model.synthesisPrompts).singleElement().asString()
                .contains(SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE);
    }
}
