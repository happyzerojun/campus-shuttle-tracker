package kr.chosun.shuttle.location;

import java.time.Instant;
import java.util.Optional;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.geo.RouteShape;
import kr.chosun.shuttle.geo.RouteShapeService;
import kr.chosun.shuttle.location.ProgressTracker.Progress;

import org.springframework.stereotype.Component;

/** 위치 한 건을 학생 화면용 상태(진행 거리, 도착 예상용 속도 포함)로 바꾼다. */
@Component
public class LiveViewFactory {

    private final RouteShapeService shapes;
    private final ProgressTracker tracker;
    private final double defaultSpeedMps;
    private final double minMovingSpeedMps;

    public LiveViewFactory(RouteShapeService shapes, ProgressTracker tracker, AppProperties props) {
        this.shapes = shapes;
        this.tracker = tracker;
        this.defaultSpeedMps = props.eta().defaultSpeedMps();
        this.minMovingSpeedMps = props.eta().minMovingSpeedMps();
    }

    public BusLiveView withLocation(long busId, String busName, long tripId, long routeId,
            double lat, double lng, Double headingDeg, Instant recordedAt, Instant receivedAt) {
        Optional<RouteShape> shape = shapes.get(routeId);
        Progress progress = shape
                .map(s -> tracker.update(tripId, s.geometry(), lat, lng, headingDeg, recordedAt))
                .orElse(null);
        Double offset = progress == null ? null : progress.offsetM();
        Double recent = progress == null ? null : progress.recentSpeedMps();
        // 최근 속도를 아직 모르거나 사실상 정차 중이면, 0으로 나누는 대신 가정 속도를 쓰고 그 사실을 표시한다.
        boolean useRecent = recent != null && recent >= minMovingSpeedMps;
        return new BusLiveView(busId, busName, tripId, routeId, lat, lng, headingDeg, offset,
                useRecent ? recent : defaultSpeedMps, useRecent ? "RECENT" : "DEFAULT",
                recordedAt.toEpochMilli(), receivedAt.toEpochMilli());
    }

    public BusLiveView withoutLocation(long busId, String busName, long tripId, long routeId) {
        return new BusLiveView(busId, busName, tripId, routeId, null, null, null, null,
                defaultSpeedMps, "DEFAULT", null, null);
    }
}
