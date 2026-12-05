package kr.chosun.shuttle.trip;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import kr.chosun.shuttle.config.AppProperties;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 날짜별 운행 기록 조회. */
@Service
public class TripRecordService {

    public record TripRecord(long tripId, long busId, String busName, boolean simulated, long routeId,
            String routeName, long startedAtMs, Long endedAtMs, String endReason, long locationCount) {
    }

    // 위치 건수는 (bus_id, recorded_at) 인덱스를 타도록 버스와 시간 범위로 좁힌 뒤 trip_id로 거른다.
    private static final String BY_DAY = """
            SELECT t.id, b.id AS bus_id, b.name AS bus_name, b.simulated, r.id AS route_id, r.name AS route_name,
                   t.started_at, t.ended_at, t.end_reason,
                   (SELECT count(*) FROM location_history h
                     WHERE h.bus_id = t.bus_id
                       AND h.recorded_at >= t.started_at - interval '60 seconds'
                       AND h.recorded_at <= COALESCE(t.ended_at, now()) + interval '60 seconds'
                       AND h.trip_id = t.id) AS location_count
            FROM trip t
            JOIN bus b ON b.id = t.bus_id
            JOIN route r ON r.id = t.route_id
            WHERE t.started_at >= ? AND t.started_at < ?
            ORDER BY t.started_at DESC
            """;

    private final JdbcTemplate jdbc;
    private final ZoneId zone;

    public TripRecordService(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.zone = props.zone();
    }

    /** 해당 날짜(한국 시간)에 시작한 운행 목록. */
    public List<TripRecord> findByDay(LocalDate day) {
        Timestamp from = Timestamp.from(day.atStartOfDay(zone).toInstant());
        Timestamp to = Timestamp.from(day.plusDays(1).atStartOfDay(zone).toInstant());
        return jdbc.query(BY_DAY, (rs, i) -> {
            Timestamp ended = rs.getTimestamp("ended_at");
            return new TripRecord(rs.getLong("id"), rs.getLong("bus_id"), rs.getString("bus_name"),
                    rs.getBoolean("simulated"), rs.getLong("route_id"), rs.getString("route_name"),
                    rs.getTimestamp("started_at").getTime(), ended == null ? null : ended.getTime(),
                    rs.getString("end_reason"), rs.getLong("location_count"));
        }, from, to);
    }
}
