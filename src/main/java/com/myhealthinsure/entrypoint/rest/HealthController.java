package com.myhealthinsure.entrypoint.rest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import com.myhealthinsure.entrypoint.rest.dto.HealthResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Cheap liveness check; needs no token. */
@ConditionalOnWebApplication
@RestController
public class HealthController {

    @GetMapping("/health")
    public HealthResponse systemHealthCheck() {
        return new HealthResponse("healthy", "LangGraph Active", "Spring Boot REST API Online");
    }
}
