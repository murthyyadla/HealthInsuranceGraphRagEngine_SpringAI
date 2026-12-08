package com.myhealthinsure.adapter.llm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkerGateTest {

    final List<String> passed = new ArrayList<>();
    final MarkerGate gate = new MarkerGate("NO_APPLICABLE_RULE", passed::add);

    void feed(String... pieces) {
        for (String piece : pieces) {
            gate.accept(piece);
        }
        gate.finish();
    }

    @Test
    void anAnswerIsPassedOnAsSoonAsItCantBeTheMarker() {
        feed("Cov", "ered: 20%", " coinsurance");

        assertThat(String.join("", passed)).isEqualTo("Covered: 20% coinsurance");
        assertThat(passed.get(0)).isEqualTo("Cov");
        assertThat(gate.declined()).isFalse();
    }

    @Test
    void theMarkerSplitAcrossPiecesPassesNothingOn() {
        feed("  NO_AP", "PLICABLE", "_RULE");

        assertThat(passed).isEmpty();
        assertThat(gate.declined()).isTrue();
    }

    @Test
    void anAnswerThatStartsLikeTheMarkerButIsntIsPassedOnWhole() {
        feed("NO_", "APPLICABLE is not what I mean");

        assertThat(String.join("", passed)).isEqualTo("NO_APPLICABLE is not what I mean");
        assertThat(gate.declined()).isFalse();
    }

    @Test
    void aShortAnswerHeldBackUntilTheEndIsStillPassedOn() {
        feed("NO_");

        assertThat(passed).containsExactly("NO_");
        assertThat(gate.declined()).isFalse();
    }

    @Test
    void anAnswerThatOnlyMentionsTheMarkerLaterIsAnAnswer() {
        feed("Covered. ", "Not NO_APPLICABLE_RULE.");

        assertThat(String.join("", passed)).isEqualTo("Covered. Not NO_APPLICABLE_RULE.");
    }
}
