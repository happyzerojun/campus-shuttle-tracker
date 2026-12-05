package kr.chosun.shuttle.location;

import java.sql.Timestamp;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 현재 운행 중인 버스들의 스냅샷. 학생 화면이 처음 열릴 때와 재연결 직후에 쓴다. */
@Service
public class LiveBusService {

    // 열린 운행을 기준으로, 같은 운행에서 받은 최신 위치만 붙인다(이전 운행의 마지막 위치는 제외).
    private static final String SNAPSHOT = """
            SELECT t.id AS trip_id, t.route_id, b.id AS bus_id, b.name AS bus_name,
                   l.lat, l.lng, l.heading_deg, l.recorded_at, l.received_at
            FROM trip t
            JOIN bus b ON b.id = t.bus_id
            LEFT JOIN bus_location_latest l ON l.bus_id = t.bus_id AND l.trip_id = t.id
            WHERE t.ended_at IS NULL
            ORDER BY b.name
            """;

    private final JdbcTemplate jdbc;
    private final LiveViewFactory views;

    public LiveBusService(JdbcTemplate jdbc, LiveViewFactory views) {
        this.jdbc = jdbc;
        this.views = views;
    }

    public List<BusLiveView> snapshot() {
        return jdbc.query(SNAPSHOT, (rs, i) -> {
            long busId = rs.getLong("bus_id");
            String busName = rs.getString("bus_name");
            long tripId = rs.getLong("trip_id");
            long routeId = rs.getLong("route_id");
            Timestamp recordedAt = rs.getTimestamp("recorded_at");
            if (recordedAt == null) {
                return views.withoutLocation(busId, busName, tripId, routeId);
            }
            double heading = rs.getDouble("heading_deg");
            Double headingDeg = rs.wasNull() ? null : heading;
            return views.withLocation(busId, busName, tripId, routeId, rs.getDouble("lat"), rs.getDouble("lng"),
                    headingDeg, recordedAt.toInstant(), rs.getTimestamp("received_at").toInstant());
        });
    }
}
