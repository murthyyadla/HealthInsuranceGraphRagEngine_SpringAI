package com.myhealthinsure.entrypoint.security;

import com.myhealthinsure.entrypoint.rest.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import tools.jackson.databind.json.JsonMapper;

/** 401 with {@code WWW-Authenticate: Bearer} and a JSON {@code detail}, for missing or bad tokens. */
public final class JsonAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String MISSING = "Missing bearer token.";
    static final String INVALID = "Invalid bearer token.";

    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException {
        String detail = authException instanceof OAuth2AuthenticationException ? INVALID : MISSING;
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(json.writeValueAsString(new ErrorResponse(detail)));
    }
}
