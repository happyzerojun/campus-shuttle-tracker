package kr.chosun.shuttle.location;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;

import kr.chosun.shuttle.config.AppProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 위치 이력을 메모리에 모았다가 주기적으로 한 번에 INSERT한다.
 *
 * <p>위치 1건마다 INSERT+커밋하면 쓰기 빈도가 곧 DB 트랜잭션 수가 된다. 이력은 실시간 화면에 쓰이지 않으므로
 * 몇 초 늦게 저장돼도 되고, 그 대신 서버가 비정상 종료되면 마지막 수 초의 이력을 잃을 수 있다(최신 위치는 즉시 저장).
 */
@Component
public class LocationHistoryBuffer {

    private static final Logger log = LoggerFactory.getLogger(LocationHistoryBuffer.class);

    private static final String INSERT = """
            INSERT INTO location_history
                (bus_id, trip_id, lat, lng, speed_mps, heading_deg, accuracy_m, recorded_at, received_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (bus_id, recorded_at) DO NOTHING
            """;

    record Entry(long busId, long tripId, LocationPoint point, Instant receivedAt) {
    }

    private final JdbcTemplate jdbc;
    private final int batchSize;
    private final int maxBufferSize;
    private final ConcurrentLinkedQueue<Entry> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger size = new AtomicInteger();

    public LocationHistoryBuffer(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.batchSize = props.history().batchSize();
        this.maxBufferSize = props.history().maxBufferSize();
    }

    public void add(long busId, long tripId, LocationPoint point, Instant receivedAt) {
        if (size.get() >= maxBufferSize) {
            // DB가 오래 응답하지 않을 때 메모리가 끝없이 늘지 않게, 가장 오래된 것부터 버린다.
            if (queue.poll() != null) {
                size.decrementAndGet();
                log.error("위치 이력 버퍼가 가득 차 가장 오래된 이력 1건을 버렸습니다 (한도 {}건)", maxBufferSize);
            }
        }
        queue.add(new Entry(busId, tripId, point, receivedAt));
        size.incrementAndGet();
    }

    public int pending() {
        return size.get();
    }

    @Scheduled(fixedDelayString = "${app.history.flush-interval-ms}")
    public void flush() {
        while (true) {
            List<Entry> batch = drain(batchSize);
            if (batch.isEmpty()) {
                return;
            }
            try {
                write(batch);
            } catch (RuntimeException e) {
                // 실패한 묶음은 되돌려 놓고 다음 주기에 다시 시도한다.
                queue.addAll(batch);
                size.addAndGet(batch.size());
                log.error("위치 이력 {}건 저장 실패, 다음 주기에 재시도합니다", batch.size(), e);
                return;
            }
        }
    }

    @PreDestroy
    void flushOnShutdown() {
        flush();
    }

    private List<Entry> drain(int max) {
        List<Entry> batch = new ArrayList<>(Math.min(max, 64));
        Entry e;
        while (batch.size() < max && (e = queue.poll()) != null) {
            size.decrementAndGet();
            batch.add(e);
        }
        return batch;
    }

    private void write(List<Entry> batch) {
        jdbc.batchUpdate(INSERT, batch, batch.size(), (ps, e) -> {
            LocationPoint p = e.point();
            ps.setLong(1, e.busId());
            ps.setLong(2, e.tripId());
            ps.setDouble(3, p.lat());
            ps.setDouble(4, p.lng());
            ps.setObject(5, p.speedMps(), Types.DOUBLE);
            ps.setObject(6, p.headingDeg(), Types.DOUBLE);
            ps.setObject(7, p.accuracyM(), Types.DOUBLE);
            ps.setTimestamp(8, Timestamp.from(p.recordedAt()));
            ps.setTimestamp(9, Timestamp.from(e.receivedAt()));
        });
    }
}
