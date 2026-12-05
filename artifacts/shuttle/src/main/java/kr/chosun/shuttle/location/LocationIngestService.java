package kr.chosun.shuttle.location;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import kr.chosun.shuttle.config.AppProperties;
import kr.chosun.shuttle.domain.OpenTrip;
import kr.chosun.shuttle.geo.GeoUtils;

import org.springframework.stereotype.Service;

/**
 * 위치 수신의 단일 진입점. 기사 화면의 전송과 시뮬레이터의 가짜 GPS가 모두 여기를 지난다.
 *
 * <ol>
 *   <li>유효한 위치는 전부 이력 버퍼에 넣는다(늦게 도착한 것도 이력으로는 가치가 있다).</li>
 *   <li>그중 가장 최신 1건으로 bus_location_latest를 "더 최신일 때만" 갱신한다.</li>
 *   <li>실제로 갱신됐을 때만 학생 화면으로 브로드캐스트한다.</li>
 * </ol>
 */
@Service
public class LocationIngestService {

    public record IngestResult(int accepted, int rejected, boolean latestUpdated) {
    }

    /** 운행 시작 직전에 측정된 위치까지는 받아 준다. */
    private static final Duration BEFORE_START_TOLERANCE = Duration.ofSeconds(60);

    private final LatestLocationDao latestDao;
    private final LocationHistoryBuffer history;
    private final LiveViewFactory views;
    private final LiveBroadcaster broadcaster;
    private final Clock clock;
    private final Duration maxFutureSkew;

    public LocationIngestService(LatestLocationDao latestDao, LocationHistoryBuffer history,
            LiveViewFactory views, LiveBroadcaster broadcaster, Clock clock, AppProperties props) {
        this.latestDao = latestDao;
        this.history = history;
        this.views = views;
        this.broadcaster = broadcaster;
        this.clock = clock;
        this.maxFutureSkew = Duration.ofSeconds(props.location().maxFutureSkewSeconds());
    }

    public IngestResult ingest(OpenTrip trip, List<LocationPoint> points) {
        Instant now = clock.instant();
        // 미래 시각을 그대로 받으면 그 한 건이 이후의 모든 정상 위치를 "더 오래된 것"으로 만들어 버린다.
        Instant latestAllowed = now.plus(maxFutureSkew);
        Instant earliestAllowed = trip.startedAt().minus(BEFORE_START_TOLERANCE);

        LocationPoint newest = null;
        int accepted = 0;
        for (LocationPoint p : points) {
            if (p.recordedAt() == null
                    || !GeoUtils.isValidLatLng(p.lat(), p.lng())
                    || p.recordedAt().isAfter(latestAllowed)
                    || p.recordedAt().isBefore(earliestAllowed)) {
                continue;
            }
            accepted++;
            history.add(trip.busId(), trip.tripId(), p, now);
            if (newest == null || p.recordedAt().isAfter(newest.recordedAt())) {
                newest = p;
            }
        }
        boolean updated = false;
        if (newest != null) {
            updated = latestDao.upsertIfNewer(trip.busId(), trip.tripId(), newest, now);
            if (updated) {
                broadcaster.location(views.withLocation(trip.busId(), trip.busName(), trip.tripId(), trip.routeId(),
                        newest.lat(), newest.lng(), newest.headingDeg(), newest.recordedAt(), now));
            }
        }
        return new IngestResult(accepted, points.size() - accepted, updated);
    }
}
