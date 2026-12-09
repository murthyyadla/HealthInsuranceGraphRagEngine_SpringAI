package com.myhealthinsure.entrypoint.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.MemberPrompt;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemberPromptTextTest {

    private static String ask(List<String> procedures, List<String> conditions) {
        return ChatController.prompt(
                        new MemberPrompt("c-1", MemberPrompt.Kind.NAME_CONDITION, procedures, conditions))
                .finalResponse();
    }

    @Test
    void askingForTheConditionListsEveryExample() {
        assertThat(ask(List.of("Knee MRI Scan", "Brain MRI Scan"),
                        List.of("Lateral Meniscus Tear", "Medial Meniscus Tear", "Epilepsy")))
                .contains("the Knee MRI Scan or Brain MRI Scan for?")
                .contains("for example: Lateral Meniscus Tear, Medial Meniscus Tear or Epilepsy.");
    }

    @Test
    void askingForTheConditionWithoutExamples() {
        assertThat(ask(List.of("Knee MRI Scan"), List.of())).endsWith("Reply with the condition.");
    }
}
