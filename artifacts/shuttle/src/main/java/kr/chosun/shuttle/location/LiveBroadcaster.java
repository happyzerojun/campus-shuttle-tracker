package kr.chosun.shuttle.location;

import java.time.Clock;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/** 실시간 이벤트를 STOMP 토픽으로 내보낸다. */
@Component
public class LiveBroadcaster {

    public static final String TOPIC = "/topic/buses";

    private final SimpMessagingTemplate messaging;
    private final Clock clock;

    public LiveBroadcaster(SimpMessagingTemplate messaging, Clock clock) {
        this.messaging = messaging;
        this.clock = clock;
    }

    public void location(BusLiveView bus) {
        messaging.convertAndSend(TOPIC, LiveEvent.location(clock.millis(), bus));
    }

    public void tripStarted(BusLiveView bus) {
        messaging.convertAndSend(TOPIC, LiveEvent.tripStarted(clock.millis(), bus));
    }

    public void tripEnded(long busId, long tripId) {
        messaging.convertAndSend(TOPIC, LiveEvent.tripEnded(clock.millis(), busId, tripId));
    }

    public void routesChanged() {
        messaging.convertAndSend(TOPIC, LiveEvent.routesChanged(clock.millis()));
    }
}
