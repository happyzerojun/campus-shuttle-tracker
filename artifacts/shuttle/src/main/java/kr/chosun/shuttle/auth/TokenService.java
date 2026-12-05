package kr.chosun.shuttle.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import kr.chosun.shuttle.config.AppProperties;

import org.springframework.stereotype.Service;

/**
 * 서버에 세션을 두지 않는 서명 토큰(HMAC-SHA256).
 *
 * <p>토큰에는 "발급 당시 PIN의 지문"이 들어 있어, PIN을 바꾸면 이전에 발급한 토큰은 더 이상 통과하지 못한다.
 * 쿠키 대신 Authorization 헤더로 보내므로 CSRF 대상이 아니고, 미리보기 iframe의 서드파티 쿠키 제한도 받지 않는다.
 */
@Service
public class TokenService {

    public enum Role {
        ADMIN, DRIVER
    }

    public record Claims(Role role, long subjectId, Instant expiresAt, String fingerprint) {
    }

    public record Issued(String token, Instant expiresAt) {
    }

    private static final String ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;
    private final Duration ttl;
    private final Clock clock;

    public TokenService(AppProperties props, Clock clock) {
        this.secret = props.tokenSecret().getBytes(StandardCharsets.UTF_8);
        this.ttl = Duration.ofHours(props.tokenTtlHours());
        this.clock = clock;
    }

    public Issued issue(Role role, long subjectId, String fingerprint) {
        Instant expiresAt = clock.instant().plus(ttl);
        String payload = role.name() + ":" + subjectId + ":" + expiresAt.getEpochSecond() + ":" + fingerprint;
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        String token = ENCODER.encodeToString(payloadBytes) + "." + ENCODER.encodeToString(hmac(payloadBytes));
        return new Issued(token, expiresAt);
    }

    /** 서명이 맞고 만료되지 않은 토큰만 돌려준다. PIN 지문 대조는 호출하는 쪽에서 한다. */
    public Optional<Claims> verify(String token) {
        if (token == null) {
            return Optional.empty();
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return Optional.empty();
        }
        try {
            byte[] payloadBytes = DECODER.decode(token.substring(0, dot));
            byte[] signature = DECODER.decode(token.substring(dot + 1));
            if (!MessageDigest.isEqual(hmac(payloadBytes), signature)) {
                return Optional.empty();
            }
            String[] parts = new String(payloadBytes, StandardCharsets.UTF_8).split(":", 4);
            if (parts.length != 4) {
                return Optional.empty();
            }
            Instant expiresAt = Instant.ofEpochSecond(Long.parseLong(parts[2]));
            if (!expiresAt.isAfter(clock.instant())) {
                return Optional.empty();
            }
            return Optional.of(new Claims(Role.valueOf(parts[0]), Long.parseLong(parts[1]), expiresAt, parts[3]));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** 비밀 값(PIN 해시 등)의 짧은 지문. 원래 값을 되짚을 수 없도록 서버 비밀키로 HMAC한다. */
    public String fingerprint(String value) {
        byte[] mac = hmac(("fp:" + value).getBytes(StandardCharsets.UTF_8));
        return ENCODER.encodeToString(mac).substring(0, 16);
    }

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("토큰 서명에 실패했습니다", e);
        }
    }
}
