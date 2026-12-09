package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.regex.Pattern;

/** Body of POST /api/v1/chat. Unknown fields are rejected (HTTP 422), not ignored. */
public final class ChatRequest {

    /** A conversation id is a UUID the API issued. */
    private static final Pattern CONVERSATION_ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @JsonProperty("user_query")
    private String userQuery = "";

    private String conversationId;

    public String userQuery() {
        return userQuery == null ? "" : userQuery;
    }

    /** The conversation a reply belongs to, from a {@link ChatPrompt}; {@code null} for a new question. */
    public String conversationId() {
        return conversationId;
    }

    @JsonProperty("conversation_id")
    void conversationId(String value) {
        if (value != null && !CONVERSATION_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("conversation_id must be one the API returned");
        }
        this.conversationId = value;
    }

    @JsonAnySetter
    void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("Unknown field: " + name);
    }

    public static ChatRequest of(String userQuery) {
        ChatRequest request = new ChatRequest();
        request.userQuery = userQuery;
        return request;
    }

    public static ChatRequest of(String userQuery, String conversationId) {
        ChatRequest request = of(userQuery);
        request.conversationId(conversationId);
        return request;
    }
}
