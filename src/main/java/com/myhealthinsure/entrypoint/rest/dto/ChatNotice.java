package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Returned with HTTP 200 when there was nothing to answer (kept for the current UI). */
public record ChatNotice(@JsonProperty("final_response") String finalResponse) {}
