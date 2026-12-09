package com.myhealthinsure.service.agent;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MemberRepliesTest {

    @ParameterizedTest
    @ValueSource(strings = {"yes", "Yes!", " YES. ", "yeah", "ok", "Sure", "yes please", "that’s right", "go ahead"})
    void approvals(String reply) {
        assertThat(MemberReplies.isApproval(reply)).isTrue();
        assertThat(MemberReplies.isRefusal(reply)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"no", "No.", "nope", "not sure", "I don't know", "I don’t know", "skip"})
    void refusals(String reply) {
        assertThat(MemberReplies.isRefusal(reply)).isTrue();
        assertThat(MemberReplies.isApproval(reply)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "yes but is a CT covered?", "Is a CT scan covered?", "know", "yesterday"})
    void neither(String reply) {
        assertThat(MemberReplies.isApproval(reply)).isFalse();
        assertThat(MemberReplies.isRefusal(reply)).isFalse();
    }
}
