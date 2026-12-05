package kr.chosun.shuttle.stats;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kr.chosun.shuttle.config.AppProperties;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 정류장별 평균 대기시간 통계. 별도의 "도착 기록" 테이블 없이 위치 이력에서 계산한다.
 *
 * <ol>
 *   <li>정류장 반경 안에 찍힌 위치를 모은다.</li>
 *   <li>같은 운행에서 연속으로 찍힌 위치는 한 번의 "방문"으로 묶고, 첫 시각을 도착 시각으로 본다.</li>
 *   <li>같은 날 같은 정류장의 연이은 도착 사이 간격이 배차 간격(h)이다.</li>
 *   <li>승객이 아무 때나 정류장에 온다고 보면 평균 대기시간은 Σh² / (2·Σh) 이다.
 *       (간격이 고르면 h/2, 들쭉날쭉할수록 길어진다. 긴 간격에 걸릴 확률이 더 높기 때문.)</li>
 * </ol>
 * 운행이 없던 시간대(점심·야간)를 대기시간으로 세지 않도록 상한을 넘는 간격은 제외한다.
 */
@Service
public class StopWaitStatsService {

    public record StopWait(long stopId, long visits, long headways, Double avgHeadwaySeconds, Double avgWaitSeconds) {
    }

    private static final String SQL = """
            WITH near AS (
                SELECT s.id AS stop_id, h.trip_id, h.recorded_at
                FROM trip t
                JOIN stop s ON s.route_id = t.route_id
                JOIN location_history h
                  ON h.bus_id = t.bus_id AND h.trip_id = t.id
                 AND h.recorded_at >= :from AND h.recorded_at < :to
                 AND h.lat BETWEEN s.lat - :dlat AND s.lat + :dlat
                 AND h.lng BETWEEN s.lng - :dlat / cos(radians(s.lat)) AND s.lng + :dlat / cos(radians(s.lat))
                WHERE t.route_id = :routeId
                  AND t.started_at < :to
                  AND COALESCE(t.ended_at, now()) >= :from
                  AND 2 * 6371000 * asin(least(1, sqrt(
                        power(sin(radians(h.lat - s.lat) / 2), 2)
                        + cos(radians(s.lat)) * cos(radians(h.lat)) * power(sin(radians(h.lng - s.lng) / 2), 2)
                      ))) <= :radius
            ),
            marked AS (
                SELECT stop_id, recorded_at,
                       lag(recorded_at) OVER (PARTITION BY stop_id, trip_id ORDER BY recorded_at) AS prev_at
                FROM near
            ),
            visits AS (
                SELECT stop_id, recorded_at AS arrived_at
                FROM marked
                WHERE prev_at IS NULL OR recorded_at - prev_at > make_interval(secs => :visitGap)
            ),
            gaps AS (
                SELECT stop_id,
                       EXTRACT(EPOCH FROM arrived_at - lag(arrived_at) OVER (
                           PARTITION BY stop_id, (arrived_at AT TIME ZONE :zone)::date ORDER BY arrived_at)) AS h
                FROM visits
            )
            SELECT stop_id,
                   count(*) AS visits,
                   count(h) FILTER (WHERE h <= :maxHeadway) AS headways,
                   avg(h) FILTER (WHERE h <= :maxHeadway) AS avg_headway,
                   sum(h * h) FILTER (WHERE h <= :maxHeadway)
                       / NULLIF(2 * sum(h) FILTER (WHERE h <= :maxHeadway), 0) AS avg_wait
            FROM gaps
            GROUP BY stop_id
            """;

    private static final double METERS_PER_DEGREE_LAT = 111_320.0;

    private final NamedParameterJdbcTemplate jdbc;
    private final ZoneId zone;
    private final AppProperties.Stats config;

    public StopWaitStatsService(NamedParameterJdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.zone = props.zone();
        this.config = props.stats();
    }

    /** from~to(양 끝 날짜 포함, 한국 시간) 동안의 정류장별 통계. 방문이 없던 정류장은 결과에 없다. */
    public Map<Long, StopWait> compute(long routeId, LocalDate from, LocalDate to) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("routeId", routeId)
                .addValue("from", Timestamp.from(from.atStartOfDay(zone).toInstant()))
                .addValue("to", Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant()))
                .addValue("dlat", config.stopRadiusMeters() / METERS_PER_DEGREE_LAT)
                .addValue("radius", config.stopRadiusMeters())
                .addValue("visitGap", (double) config.visitGapSeconds())
                .addValue("maxHeadway", config.maxHeadwayMinutes() * 60.0)
                .addValue("zone", zone.getId());
        List<StopWait> rows = jdbc.query(SQL, params, (rs, i) -> new StopWait(
                rs.getLong("stop_id"), rs.getLong("visits"), rs.getLong("headways"),
                toDouble(rs.getObject("avg_headway")), toDouble(rs.getObject("avg_wait"))));
        Map<Long, StopWait> byStop = new HashMap<>();
        for (StopWait row : rows) {
            byStop.put(row.stopId(), row);
        }
        return byStop;
    }

    private static Double toDouble(Object value) {
        return value == null ? null : ((Number) value).doubleValue();
    }
}
