package kr.chosun.shuttle.location;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 실시간 이벤트를 STOMP 토픽으로 내보낸다.
 *
 * <p>위치는 받는 즉시 방송하지 않고 버스당 최신 1건만 모아 두었다가 일정 주기(기본 1초)로 한 메시지에 묶어 보낸다.
 * 받는 즉시 보내면 메시지 수가 "위치 수신 횟수 × 접속자 수"가 되고, 그 반복 전송을 기사의 HTTP 요청 스레드가 떠안는다.
 * 묶어 보내면 접속자 한 명이 받는 메시지는 버스 수와 무관하게 주기당 1건이다. 대신 학생 화면 반영이 최대 한 주기 늦어진다.
 * 운행 시작·종료처럼 드문 이벤트는 바로 보낸다.
 */
@Component
public class LiveBroadcaster {

    public static final String TOPIC = "/topic/buses";
    /** 한 메시지에 담는 최대 버스 수. 버스가 많아져도 메시지 한 건이 연결당 송신 버퍼를 넘지 않게 한다. */
    static final int MAX_BUSES_PER_MESSAGE = 50;

    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private final ConcurrentHashMap<Long, BusLiveView> pending = new ConcurrentHashMap<>();

    public LiveBroadcaster(SimpMessagingTemplate messaging, Clock clock) {
        this.messaging = messaging;
        this.clock = clock;
    }

    /** 다음 방송 때 보낼 위치로 등록한다. 같은 버스의 위치가 이미 기다리고 있으면 더 최신인 쪽만 남긴다. */
    public void location(BusLiveView bus) {
        pending.merge(bus.busId(), bus, (waiting, incoming) -> isNewer(incoming, waiting) ? incoming : waiting);
    }

    @Scheduled(fixedRateString = "${app.broadcast.interval-ms}")
    public void flushLocations() {
        if (pending.isEmpty()) {
            return;
        }
        List<BusLiveView> batch = new ArrayList<>();
        for (Long busId : pending.keySet()) {
            BusLiveView bus = pending.remove(busId);
            if (bus != null) {
                batch.add(bus);
            }
        }
        for (int from = 0; from < batch.size(); from += MAX_BUSES_PER_MESSAGE) {
            List<BusLiveView> chunk = batch.subList(from, Math.min(from + MAX_BUSES_PER_MESSAGE, batch.size()));
            messaging.convertAndSend(TOPIC, LiveEvent.locations(clock.millis(), List.copyOf(chunk)));
        }
    }

    public void tripStarted(BusLiveView bus) {
        messaging.convertAndSend(TOPIC, LiveEvent.tripStarted(clock.millis(), bus));
    }

    public void tripEnded(long busId, long tripId) {
        // 끝난 운행의 위치가 종료 알림보다 늦게 나가 버스가 지도에 다시 나타나지 않게, 기다리던 위치를 버린다.
        pending.computeIfPresent(busId, (id, waiting) -> waiting.tripId() == tripId ? null : waiting);
        messaging.convertAndSend(TOPIC, LiveEvent.tripEnded(clock.millis(), busId, tripId));
    }

    public void routesChanged() {
        messaging.convertAndSend(TOPIC, LiveEvent.routesChanged(clock.millis()));
    }

    private static boolean isNewer(BusLiveView a, BusLiveView b) {
        if (a.tripId() != b.tripId()) {
            return a.tripId() > b.tripId();
        }
        return a.recordedAtMs() != null && (b.recordedAtMs() == null || a.recordedAtMs() > b.recordedAtMs());
    }
}
