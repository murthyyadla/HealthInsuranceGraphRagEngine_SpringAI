package com.myhealthinsure.adapter.auth;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

/**
 * Claim checks every member token must pass, on top of the RS256 signature: it must expire, be
 * unexpired (within {@code clockSkew}), come from the configured issuer and audience when set,
 * and carry non-blank {@code member_id} and {@code plan_id} claims.
 */
public final class MemberJwtValidators {

    public static final String MEMBER_ID = "member_id";
    public static final String PLAN_ID = "plan_id";

    private MemberJwtValidators() {}

    public static OAuth2TokenValidator<Jwt> create(String issuer, String audience, Duration clockSkew) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(new JwtClaimValidator<Object>(JwtClaimNames.EXP, value -> value != null));
        validators.add(new JwtTimestampValidator(clockSkew));
        validators.add(new JwtClaimValidator<Object>(MEMBER_ID, nonBlankString()));
        validators.add(new JwtClaimValidator<Object>(PLAN_ID, nonBlankString()));
        if (issuer != null && !issuer.isBlank()) {
            validators.add(new JwtIssuerValidator(issuer));
        }
        if (audience != null && !audience.isBlank()) {
            validators.add(new JwtAudienceValidator(audience));
        }
        return new DelegatingOAuth2TokenValidator<>(validators);
    }

    private static Predicate<Object> nonBlankString() {
        return value -> value instanceof String s && !s.isBlank();
    }
}
