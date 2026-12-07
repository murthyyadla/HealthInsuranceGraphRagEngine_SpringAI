package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Body of POST /api/v1/chat. Unknown fields are rejected (HTTP 422), not ignored. */
public final class ChatRequest {

    @JsonProperty("user_query")
    private String userQuery = "";

    public String userQuery() {
        return userQuery == null ? "" : userQuery;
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
}
