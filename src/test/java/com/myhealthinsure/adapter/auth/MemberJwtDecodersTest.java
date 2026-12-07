package com.myhealthinsure.adapter.auth;

import static com.myhealthinsure.support.JwtTestSupport.AUDIENCE;
import static com.myhealthinsure.support.JwtTestSupport.ISSUER;
import static com.myhealthinsure.support.JwtTestSupport.OTHER_KEY;
import static com.myhealthinsure.support.JwtTestSupport.claims;
import static com.myhealthinsure.support.JwtTestSupport.sign;
import static com.myhealthinsure.support.JwtTestSupport.signHs256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.support.JwtTestSupport.JwksServer;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Real RS256 signatures, verified against keys fetched from a local JWKS endpoint. */
class MemberJwtDecodersTest {

    static JwksServer jwks;

    @BeforeAll
    static void startJwks() throws Exception {
        jwks = new JwksServer();
    }

    @AfterAll
    static void stopJwks() {
        jwks.close();
    }

    static JwtDecoder decoder(String jwksUrl) {
        return MemberJwtDecoders.fromJwksUrl(
                jwksUrl,
                List.of("RS256"),
                Duration.ofSeconds(2),
                MemberJwtValidators.create(ISSUER, AUDIENCE, Duration.ZERO));
    }

    static String tokenWith(Consumer<Map<String, Object>> change) {
        Map<String, Object> claims = claims();
        change.accept(claims);
        return sign(claims);
    }

    @Test
    void validTokenYieldsMemberAndPlan() {
        Jwt jwt = decoder(jwks.url()).decode(sign(claims()));

        assertThat(jwt.getClaimAsString("member_id")).isEqualTo("M-1001");
        assertThat(jwt.getClaimAsString("plan_id")).isEqualTo("PPO-GOLD");
    }

    static Stream<Arguments> untrustworthyTokens() {
        return Stream.of(
                Arguments.of("wrong-signer", sign(claims(), OTHER_KEY)),
                Arguments.of("expired", tokenWith(c -> c.put("exp", Date.from(Instant.now().minusSeconds(60))))),
                Arguments.of("no-exp", tokenWith(c -> c.remove("exp"))),
                Arguments.of("wrong-issuer", tokenWith(c -> c.put("iss", "https://evil.example.test/"))),
                Arguments.of("wrong-audience", tokenWith(c -> c.put("aud", "another-api"))),
                Arguments.of("no-member_id", tokenWith(c -> c.remove("member_id"))),
                Arguments.of("no-plan_id", tokenWith(c -> c.remove("plan_id"))),
                Arguments.of("blank-plan_id", tokenWith(c -> c.put("plan_id", "  "))),
                Arguments.of("hs256-downgrade", signHs256(claims())),
                Arguments.of("garbage", "not-a-jwt"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("untrustworthyTokens")
    void untrustworthyTokensAreRejected(String name, String token) {
        assertThatThrownBy(() -> decoder(jwks.url()).decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void unreachableJwksEndpointRejectsTheToken() {
        assertThatThrownBy(() -> decoder("http://127.0.0.1:1/jwks.json").decode(sign(claims())))
                .isInstanceOf(JwtException.class);
    }
}
