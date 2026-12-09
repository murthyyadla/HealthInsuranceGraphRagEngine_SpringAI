package com.myhealthinsure.adapter.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.support.FakeChatModel;
import com.myhealthinsure.domain.port.AnswerTokens;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    void aStreamedHandbookAnswerArrivesInPiecesAndWhole() {
        var model = new FakeChatModel();
        List<String> pieces = new ArrayList<>();

        String answer = adapter(model).answerFromHandbook("q", "MRI: covered", pieces::add);

        assertThat(model.streamedCalls).isEqualTo(1);
        assertThat(pieces).hasSizeGreaterThan(1);
        assertThat(String.join("", pieces)).isEqualTo(answer).contains("MRI: covered");
    }

    @Test
    void aStreamedGraphAnswerArrivesInPieces() {
        var model = new FakeChatModel();
        List<String> pieces = new ArrayList<>();

        Optional<String> answer = adapter(model).answerFromGraph(
                "q", List.of(Map.of("rule", "20% coinsurance")), pieces::add);

        assertThat(answer).isPresent();
        assertThat(String.join("", pieces)).isEqualTo(answer.get()).contains("20% coinsurance");
    }

    @Test
    void aStreamedGraphAnswerThatDeclinesStreamsNothing() {
        var model = new FakeChatModel();
        model.graphAnswerReply = SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE;
        List<String> pieces = new ArrayList<>();

        Optional<String> answer = adapter(model).answerFromGraph(
                "shoulder MRI?", List.of(Map.of("procedure", "Knee MRI Scan")), pieces::add);

        assertThat(answer).isEmpty();
        assertThat(pieces).isEmpty();
    }

    @Test
    void withoutATokenSinkAnswersAreNotStreamed() {
        var model = new FakeChatModel();

        adapter(model).answerFromHandbook("q", "ctx", AnswerTokens.NONE);

        assertThat(model.streamedCalls).isZero();
    }

    @Test
    void termExtractionGetsItsOwnOptions() {
        var model = new FakeChatModel();
        var llm = new SpringAiCoverageLanguageModel(
                ChatClient.create(model),
                () -> OpenAiChatOptions.builder().reasoningEffort("minimal"),
                () -> OpenAiChatOptions.builder().reasoningEffort("low"));

        llm.extractTerms("Is a knee MRI covered?");
        llm.answerFromHandbook("q", "MRI: covered");

        assertThat(reasoningEffort(model, "extract")).isEqualTo("minimal");
        assertThat(reasoningEffort(model, "synthesis")).isEqualTo("low");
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
        assertThat(terms.planYears()).isEmpty();
    }

    @Test
    void extractsThePlanYearsAQuestionNamesKeepingOnlyPlausibleYears() {
        var model = new FakeChatModel(List.of("torn meniscus"), List.of("Imaging (MRI)"));
        // 73721 is a CPT code and 150 a copay: neither is a plan year.
        model.planYears = List.of(2026, 2025, 2026, 73721, 150);

        var terms = adapter(model).extractTerms("Compare torn meniscus MRI in 2026 and 2025");

        assertThat(terms.planYears()).containsExactly(2025, 2026);
    }

    @Test
    void atMostFivePlanYearsAreKept() {
        var model = new FakeChatModel();
        model.planYears = List.of(2020, 2021, 2022, 2023, 2024, 2025, 2026);

        assertThat(adapter(model).extractTerms("every year").planYears())
                .containsExactly(2020, 2021, 2022, 2023, 2024);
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

    /** Regression: passages with www.cigna.com but no insurer name were answered "Cigna". */
    @Test
    void theHandbookPromptNamesTheInsurerSoItIsNotGuessedFromAWebAddress() {
        var model = new FakeChatModel();

        adapter(model).answerFromHandbook("q", "See www.cigna.com/ifp-providers");

        assertThat(model.synthesisPrompts).singleElement().asString()
                .contains("The member's insurer is Boston Health and Life Insurance Co.");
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

    @Test
    void graphRecordsReachTheModelAsJsonWithIsoDates() {
        assertThat(SpringAiCoverageLanguageModel.recordsJson(List.of(
                        Map.of("plan_version", Map.of("validFrom", java.time.LocalDate.of(2026, 1, 1))))))
                .isEqualTo("[{\"plan_version\":{\"validFrom\":\"2026-01-01\"}}]");
    }

    @Test
    void malformedExtractionOutputMeansNoTerms() {
        for (String reply : List.of("I can't help with that.", "{\"extracted_symptoms\": \"not a list\"}", "")) {
            var model = new FakeChatModel();
            model.extractionReply = reply;

            assertThat(adapter(model).extractTerms("q").isEmpty()).as(reply).isTrue();
        }
    }
}
