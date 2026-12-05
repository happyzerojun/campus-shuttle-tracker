package kr.chosun.shuttle.location;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** bus_location_latest: 버스당 1행의 최신 위치. */
@Repository
public class LatestLocationDao {

    /**
     * 한 문장으로 "없으면 넣고, 있으면 더 최신일 때만 덮어쓴다".
     * 조건 비교가 DB 안에서 행 잠금과 함께 일어나므로, 요청이 동시에 오거나 순서가 뒤바뀌어 도착해도
     * 오래된 위치가 최신 위치를 덮어쓰지 못한다. 새 운행(trip_id가 더 큼)은 이전 운행의 행을 대체한다.
     */
    private static final String UPSERT_IF_NEWER = """
            INSERT INTO bus_location_latest AS cur
                (bus_id, trip_id, lat, lng, speed_mps, heading_deg, recorded_at, received_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (bus_id) DO UPDATE SET
                trip_id = EXCLUDED.trip_id,
                lat = EXCLUDED.lat,
                lng = EXCLUDED.lng,
                speed_mps = EXCLUDED.speed_mps,
                heading_deg = EXCLUDED.heading_deg,
                recorded_at = EXCLUDED.recorded_at,
                received_at = EXCLUDED.received_at
            WHERE EXCLUDED.trip_id > cur.trip_id
               OR (EXCLUDED.trip_id = cur.trip_id AND EXCLUDED.recorded_at > cur.recorded_at)
            """;

    private final JdbcTemplate jdbc;

    public LatestLocationDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return 최신 위치가 실제로 갱신(또는 신규 삽입)됐으면 true, 더 오래된 위치라 무시됐으면 false */
    public boolean upsertIfNewer(long busId, long tripId, LocationPoint p, Instant receivedAt) {
        int rows = jdbc.update(UPSERT_IF_NEWER, ps -> {
            ps.setLong(1, busId);
            ps.setLong(2, tripId);
            ps.setDouble(3, p.lat());
            ps.setDouble(4, p.lng());
            ps.setObject(5, p.speedMps(), Types.DOUBLE);
            ps.setObject(6, p.headingDeg(), Types.DOUBLE);
            ps.setTimestamp(7, Timestamp.from(p.recordedAt()));
            ps.setTimestamp(8, Timestamp.from(receivedAt));
        });
        return rows > 0;
    }
}
