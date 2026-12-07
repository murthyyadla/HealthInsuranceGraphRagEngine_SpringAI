package com.myhealthinsure.adapter.auth;

import java.time.Duration;
import java.util.List;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

/**
 * Decoders for member tokens: signature checked against the issuer's JWKS (keys cached by
 * Nimbus, refreshed on an unknown key id), only the configured algorithms accepted (RS256 by
 * default, so a token signed with a shared secret is refused), then {@link MemberJwtValidators}.
 */
public final class MemberJwtDecoders {

    private MemberJwtDecoders() {}

    public static NimbusJwtDecoder fromJwksUrl(
            String jwksUrl,
            List<String> algorithms,
            Duration jwksTimeout,
            OAuth2TokenValidator<Jwt> validator) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(jwksTimeout);
        requestFactory.setReadTimeout(jwksTimeout);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwksUrl)
                .jwsAlgorithms(allowed -> {
                    allowed.clear();
                    algorithms.stream().map(MemberJwtDecoders::algorithm).forEach(allowed::add);
                })
                .restOperations(new RestTemplate(requestFactory))
                .build();
        decoder.setJwtValidator(validator);
        return decoder;
    }

    private static SignatureAlgorithm algorithm(String name) {
        SignatureAlgorithm algorithm = SignatureAlgorithm.from(name);
        if (algorithm == null) {
            throw new IllegalArgumentException("Unsupported JWT signature algorithm: " + name);
        }
        return algorithm;
    }
}
