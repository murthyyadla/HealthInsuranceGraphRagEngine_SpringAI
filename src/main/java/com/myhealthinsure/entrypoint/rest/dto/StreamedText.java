package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** A piece of a streamed answer: the body of a {@code token} event from /api/v1/chat/stream. */
public record StreamedText(@JsonProperty("text") String text) {}
