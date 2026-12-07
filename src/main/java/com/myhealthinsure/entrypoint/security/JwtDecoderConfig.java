package com.myhealthinsure.entrypoint.security;

import com.myhealthinsure.adapter.auth.MemberJwtDecoders;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/** Production token verification against the issuer's JWKS. Refuses to start without it. */
@Configuration
@ConditionalOnWebApplication
public class JwtDecoderConfig {

    @Bean
    JwtDecoder jwtDecoder(AppProperties properties) {
        AppProperties.Jwt jwt = properties.jwt();
        if (jwt.jwksUrl() == null || jwt.jwksUrl().isBlank()) {
            throw new IllegalStateException(
                    "JWT_JWKS_URL must be set: the chat API only accepts verified tokens.");
        }
        return MemberJwtDecoders.fromJwksUrl(
                jwt.jwksUrl(),
                jwt.algorithms(),
                jwt.jwksTimeout(),
                MemberJwtValidators.create(jwt.issuer(), jwt.audience(), jwt.clockSkew()));
    }
}
