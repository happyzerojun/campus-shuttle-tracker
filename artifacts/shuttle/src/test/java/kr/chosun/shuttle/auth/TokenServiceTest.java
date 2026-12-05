package kr.chosun.shuttle.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import kr.chosun.shuttle.auth.TokenService.Role;
import kr.chosun.shuttle.config.AppProperties;

import org.junit.jupiter.api.Test;

class TokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-03-02T00:00:00Z");

    private static TokenService service(String secret, Instant now) {
        AppProperties props = new AppProperties(
                "0000", secret, false, null, ZoneId.of("Asia/Seoul"), 12,
                new AppProperties.Location(30, 10, 100),
                new AppProperties.Eta(5.0, 90, 1.0),
                new AppProperties.History(5000, 500, 50000),
                new AppProperties.Simulator(3000, 25, 12, false),
                new AppProperties.Stats(50, 90, 60),
                new AppProperties.Trip(30));
        return new TokenService(props, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void 발급한_토큰은_검증을_통과하고_내용이_보존된다() {
        TokenService tokens = service("secret-secret-secret", NOW);
        String token = tokens.issue(Role.DRIVER, 7, "fp").token();

        assertThat(tokens.verify(token)).hasValueSatisfying(c -> {
            assertThat(c.role()).isEqualTo(Role.DRIVER);
            assertThat(c.subjectId()).isEqualTo(7);
            assertThat(c.fingerprint()).isEqualTo("fp");
            assertThat(c.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(12)));
        });
    }

    @Test
    void 변조되었거나_다른_키로_서명됐거나_만료된_토큰은_거부한다() {
        TokenService tokens = service("secret-secret-secret", NOW);
        String token = tokens.issue(Role.DRIVER, 7, "fp").token();

        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("ADMIN:0:9999999999:fp".getBytes());
        String forged = forgedPayload + token.substring(token.indexOf('.'));

        assertThat(tokens.verify(forged)).isEmpty();
        assertThat(service("another-secret-value", NOW).verify(token)).isEmpty();
        assertThat(service("secret-secret-secret", NOW.plus(Duration.ofHours(13))).verify(token)).isEmpty();
        assertThat(tokens.verify("not-a-token")).isEmpty();
        assertThat(tokens.verify(null)).isEmpty();
    }
}
