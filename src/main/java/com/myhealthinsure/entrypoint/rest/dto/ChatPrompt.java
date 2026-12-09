package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Returned with HTTP 200 when the flow paused to ask the member something. Like a notice, the
 * text is in {@code final_response}; the member's reply, sent with {@code conversation_id},
 * resumes the flow. {@code awaiting} is {@code condition_approval} or {@code condition}.
 */
public record ChatPrompt(
        @JsonProperty("final_response") String finalResponse,
        @JsonProperty("conversation_id") String conversationId,
        @JsonProperty("awaiting") String awaiting) {}
