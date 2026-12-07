package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record HealthResponse(
        @JsonProperty("status") String status,
        @JsonProperty("engine") String engine,
        @JsonProperty("api_gateway") String apiGateway) {}
