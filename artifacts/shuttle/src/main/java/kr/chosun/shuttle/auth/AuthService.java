package kr.chosun.shuttle.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Optional;

import kr.chosun.shuttle.auth.TokenService.Claims;
import kr.chosun.shuttle.auth.TokenService.Issued;
import kr.chosun.shuttle.auth.TokenService.Role;
import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.domain.BusRepository;
import kr.chosun.shuttle.web.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** PIN 로그인과 토큰 검증. */
@Service
public class AuthService {

    public record DriverLogin(Issued issued, Bus bus) {
    }

    private static final String ADMIN_KEY = "admin";

    private final TokenService tokens;
    private final LoginAttemptLimiter limiter;
    private final BusRepository busRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminPin;

    public AuthService(TokenService tokens, LoginAttemptLimiter limiter, BusRepository busRepository,
            PasswordEncoder passwordEncoder, AppProperties props) {
        this.tokens = tokens;
        this.limiter = limiter;
        this.busRepository = busRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminPin = props.adminPin();
    }

    public Issued loginAdmin(String pin) {
        ensureNotLocked(ADMIN_KEY);
        if (!constantTimeEquals(pin, adminPin)) {
            limiter.recordFailure(ADMIN_KEY);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "관리자 PIN이 올바르지 않습니다");
        }
        limiter.recordSuccess(ADMIN_KEY);
        return tokens.issue(Role.ADMIN, 0, tokens.fingerprint(adminPin));
    }

    public DriverLogin loginDriver(long busId, String pin) {
        String key = "bus:" + busId;
        ensureNotLocked(key);
        Optional<Bus> bus = busRepository.findById(busId).filter(b -> b.isActive() && !b.isSimulated());
        if (bus.isEmpty() || !passwordEncoder.matches(pin, bus.get().getPinHash())) {
            limiter.recordFailure(key);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "차량 또는 PIN이 올바르지 않습니다");
        }
        limiter.recordSuccess(key);
        return new DriverLogin(tokens.issue(Role.DRIVER, busId, tokens.fingerprint(bus.get().getPinHash())), bus.get());
    }

    public boolean isValidAdmin(String token) {
        return tokens.verify(token)
                .filter(c -> c.role() == Role.ADMIN && c.fingerprint().equals(tokens.fingerprint(adminPin)))
                .isPresent();
    }

    /** 유효한 기사 토큰이면 차량을 돌려준다. PIN이 바뀌었거나 차량이 중지됐으면 통과하지 못한다. */
    public Optional<Bus> resolveDriver(String token) {
        Optional<Claims> claims = tokens.verify(token).filter(c -> c.role() == Role.DRIVER);
        if (claims.isEmpty()) {
            return Optional.empty();
        }
        return busRepository.findById(claims.get().subjectId())
                .filter(b -> b.isActive() && !b.isSimulated())
                .filter(b -> claims.get().fingerprint().equals(tokens.fingerprint(b.getPinHash())));
    }

    private void ensureNotLocked(String key) {
        Duration locked = limiter.lockedFor(key);
        if (!locked.isZero()) {
            long minutes = Math.max(1, (locked.toSeconds() + 59) / 60);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "PIN을 여러 번 틀려 잠겼습니다. 약 " + minutes + "분 후 다시 시도해 주세요");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] da = sha.digest(a.getBytes(StandardCharsets.UTF_8));
            byte[] db = sha.digest(b.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(da, db);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
