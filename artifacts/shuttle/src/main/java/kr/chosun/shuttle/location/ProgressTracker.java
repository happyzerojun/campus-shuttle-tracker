package kr.chosun.shuttle.location;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.geo.GeoUtils;
import kr.chosun.shuttle.geo.RouteGeometry;

import org.springframework.stereotype.Component;

/**
 * 운행별 "노선 위 진행 거리(offset)"와 "최근 속도"를 메모리에 유지한다.
 *
 * <p>최근 속도 = 최근 N초 동안 경로를 따라 전진한 거리 / 경과 시간. 정류장 정차 시간도 포함되므로
 * GPS 순간 속도보다 도착 예상에 더 알맞다. 서버를 다시 시작하면 비워지며, 다음 위치부터 다시 쌓인다.
 *
 * <p>같은 도로를 왕복하는 구간에서는 좌표만으로 "가는 길"인지 "오는 길"인지 알 수 없다. 그래서 직전 위치에서
 * 실제로 움직인 방향(없으면 기기가 알려 준 방위)을 경로 투영에 넘겨, 경로가 그 방향으로 흐르는 쪽을 고른다.
 */
@Component
public class ProgressTracker {

    public record Progress(double offsetM, Double recentSpeedMps) {
    }

    private record Sample(Instant at, double stepM) {
    }

    private static final class State {
        Double lastOffset;
        Instant lastAt;
        /** 이동 방향을 재는 기준점. GPS 흔들림보다 충분히 멀리 움직였을 때만 옮긴다. */
        double anchorLat;
        double anchorLng;
        boolean hasAnchor;
        final Deque<Sample> samples = new ArrayDeque<>();
    }

    /** 이보다 오래 위치가 끊겼다면 직전 위치와의 연속성을 믿지 않는다. */
    private static final Duration CONTINUITY_GAP = Duration.ofSeconds(120);
    /** 속도를 말하려면 최소 이만큼의 관측 구간이 필요하다. */
    private static final Duration MIN_SPEED_SPAN = Duration.ofSeconds(10);
    /** 기준점에서 이만큼 움직여야 이동 방향을 믿는다(GPS 흔들림보다 커야 한다). */
    private static final double MIN_BEARING_MOVE_M = 10.0;
    /** 경로 위에서 이 속도(약 144km/h)보다 빠르게 옮겨 갔다면 이동이 아니라 위치를 다시 잡은 것으로 본다. */
    private static final double MAX_PLAUSIBLE_SPEED_MPS = 40.0;
    private static final double RELOCATION_SLACK_M = 50.0;

    private final Duration window;
    private final Map<Long, State> byTrip = new ConcurrentHashMap<>();

    public ProgressTracker(AppProperties props) {
        this.window = Duration.ofSeconds(props.eta().speedWindowSeconds());
    }

    public Progress update(long tripId, RouteGeometry geometry, double lat, double lng, Instant at) {
        return update(tripId, geometry, lat, lng, null, at);
    }

    /** @param deviceHeadingDeg 기기가 알려 준 진행 방위(도). 없으면 null */
    public Progress update(long tripId, RouteGeometry geometry, double lat, double lng, Double deviceHeadingDeg,
            Instant at) {
        State s = byTrip.computeIfAbsent(tripId, id -> new State());
        synchronized (s) {
            if (s.lastAt != null && !at.isAfter(s.lastAt)) {
                return new Progress(s.lastOffset, speed(s));
            }
            Double last = s.lastOffset;
            double elapsedSeconds = s.lastAt == null ? 0 : Duration.between(s.lastAt, at).toMillis() / 1000.0;
            if (s.lastAt != null && Duration.between(s.lastAt, at).compareTo(CONTINUITY_GAP) > 0) {
                last = null;
                s.samples.clear();
                s.hasAnchor = false;
            }
            double offset = geometry.project(lat, lng, last, travelBearing(s, lat, lng, deviceHeadingDeg));
            double step = 0;
            if (last != null) {
                double delta = geometry.signedDelta(last, offset);
                if (Math.abs(delta) > MAX_PLAUSIBLE_SPEED_MPS * elapsedSeconds + RELOCATION_SLACK_M) {
                    // 왕복 구간에서 반대편 통과 지점으로 잡았다가 바로잡은 경우 등. 이 이동을 속도에 넣으면 안 된다.
                    s.samples.clear();
                } else {
                    step = Math.max(0, delta);
                }
            }
            s.samples.addLast(new Sample(at, step));
            Instant cutoff = at.minus(window);
            while (s.samples.size() > 1 && s.samples.peekFirst().at().isBefore(cutoff)) {
                s.samples.removeFirst();
            }
            s.lastOffset = offset;
            s.lastAt = at;
            return new Progress(offset, speed(s));
        }
    }

    /** 직전 기준점에서 실제로 움직인 방향. 거의 움직이지 않았으면 기기가 알려 준 방위를 쓴다. */
    private static Double travelBearing(State s, double lat, double lng, Double deviceHeadingDeg) {
        if (!s.hasAnchor) {
            s.anchorLat = lat;
            s.anchorLng = lng;
            s.hasAnchor = true;
            return deviceHeadingDeg;
        }
        if (GeoUtils.haversineMeters(s.anchorLat, s.anchorLng, lat, lng) < MIN_BEARING_MOVE_M) {
            return deviceHeadingDeg;
        }
        double bearing = GeoUtils.bearingDegrees(s.anchorLat, s.anchorLng, lat, lng);
        s.anchorLat = lat;
        s.anchorLng = lng;
        return bearing;
    }

    public Optional<Progress> peek(long tripId) {
        State s = byTrip.get(tripId);
        if (s == null) {
            return Optional.empty();
        }
        synchronized (s) {
            return s.lastOffset == null ? Optional.empty() : Optional.of(new Progress(s.lastOffset, speed(s)));
        }
    }

    public void remove(long tripId) {
        byTrip.remove(tripId);
    }

    /** 노선 모양이 바뀌면 기존 offset이 의미를 잃으므로 전부 비운다. */
    public void clear() {
        byTrip.clear();
    }

    private Double speed(State s) {
        if (s.samples.size() < 2) {
            return null;
        }
        Sample first = s.samples.peekFirst();
        Sample last = s.samples.peekLast();
        Duration span = Duration.between(first.at(), last.at());
        if (span.compareTo(MIN_SPEED_SPAN) < 0) {
            return null;
        }
        double distance = 0;
        boolean skippedFirst = false;
        for (Sample sample : s.samples) {
            if (!skippedFirst) {
                // 첫 샘플의 이동량은 관측 구간 밖에서 일어난 이동이다.
                skippedFirst = true;
                continue;
            }
            distance += sample.stepM();
        }
        return distance / (span.toMillis() / 1000.0);
    }
}
