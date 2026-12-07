package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ErrorResponse(@JsonProperty("detail") String detail) {}
