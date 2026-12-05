package kr.chosun.shuttle.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * PIN 대입 공격 방어. 대상(차량 또는 관리자)별로 실패가 누적되면 일정 시간 로그인을 잠근다.
 * IP가 아니라 대상 기준이라 프록시 헤더 위조로 우회할 수 없다(대신 남이 일부러 잠글 수 있다는 한계가 있다).
 * 상태는 메모리에만 있으므로 서버를 다시 시작하면 초기화된다.
 */
@Component
public class LoginAttemptLimiter {

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(10);
    static final Duration LOCK = Duration.ofMinutes(10);

    private static final class Entry {
        int failures;
        Instant windowStart;
        Instant lockedUntil;
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    /** @return 잠겨 있으면 남은 시간, 아니면 Duration.ZERO */
    public Duration lockedFor(String key) {
        Entry e = entries.get(key);
        if (e == null) {
            return Duration.ZERO;
        }
        synchronized (e) {
            Instant now = clock.instant();
            if (e.lockedUntil != null && e.lockedUntil.isAfter(now)) {
                return Duration.between(now, e.lockedUntil);
            }
            return Duration.ZERO;
        }
    }

    public void recordFailure(String key) {
        Entry e = entries.computeIfAbsent(key, k -> new Entry());
        synchronized (e) {
            Instant now = clock.instant();
            if (e.windowStart == null || Duration.between(e.windowStart, now).compareTo(WINDOW) > 0) {
                e.windowStart = now;
                e.failures = 0;
            }
            e.failures++;
            if (e.failures >= MAX_FAILURES) {
                e.lockedUntil = now.plus(LOCK);
                e.failures = 0;
                e.windowStart = null;
            }
        }
    }

    public void recordSuccess(String key) {
        entries.remove(key);
    }
}
