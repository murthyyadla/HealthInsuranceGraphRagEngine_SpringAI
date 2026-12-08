package com.myhealthinsure.entrypoint.security;

import com.myhealthinsure.entrypoint.rest.dto.ErrorResponse;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Failed bearer-token authentication. A token that can't be verified because the issuer's JWKS
 * can't be fetched is our outage, not the caller's fault: 503 with a JSON {@code detail}, rather
 * than Spring Security's default of rethrowing it as a 500. Every other failure is a bad token,
 * answered by the 401 entry point.
 */
public final class JsonAuthenticationFailureHandler implements AuthenticationFailureHandler {

    static final String UNAVAILABLE = "Token verification is unavailable; try again shortly.";
    static final String RETRY_AFTER_SECONDS = "30";

    private static final Logger log = LoggerFactory.getLogger(JsonAuthenticationFailureHandler.class);

    private final AuthenticationEntryPoint invalidToken;
    private final JsonMapper json = JsonMapper.builder().build();

    public JsonAuthenticationFailureHandler(AuthenticationEntryPoint invalidToken) {
        this.invalidToken = invalidToken;
    }

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException exception) throws IOException, ServletException {
        if (!(exception instanceof AuthenticationServiceException)) {
            invalidToken.commence(request, response, exception);
            return;
        }
        log.atWarn()
                .setCause(exception)
                .addKeyValue("path", request.getRequestURI())
                .log("Token verification unavailable: the JWKS endpoint could not be read");
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(json.writeValueAsString(new ErrorResponse(UNAVAILABLE)));
    }
}
