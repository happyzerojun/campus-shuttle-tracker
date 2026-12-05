package kr.chosun.shuttle.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class LiveBroadcasterTest {

    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final LiveBroadcaster broadcaster = new LiveBroadcaster(messaging, Clock.systemUTC());

    @Test
    void 위치는_바로_보내지_않고_버스당_최신_1건만_묶어_한_메시지로_보낸다() {
        broadcaster.location(view(1, 10, 1_000));
        broadcaster.location(view(1, 10, 3_000));
        broadcaster.location(view(1, 10, 2_000)); // 순서가 뒤바뀌어 등록돼도 더 최신인 쪽이 남는다
        broadcaster.location(view(2, 20, 1_500));
        verify(messaging, never()).convertAndSend(eq(LiveBroadcaster.TOPIC), any(Object.class));

        broadcaster.flushLocations();

        List<LiveEvent> sent = sent(1);
        assertThat(sent.get(0).type()).isEqualTo("LOCATIONS");
        assertThat(sent.get(0).buses()).extracting(BusLiveView::busId, BusLiveView::recordedAtMs)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(1L, 3_000L),
                        org.assertj.core.groups.Tuple.tuple(2L, 1_500L));

        // 이미 보낸 위치를 다음 주기에 또 보내지 않는다.
        broadcaster.flushLocations();
        sent(1);
    }

    @Test
    void 운행이_끝나면_기다리던_그_운행의_위치는_버린다() {
        broadcaster.location(view(1, 10, 1_000));
        broadcaster.location(view(2, 20, 1_000));

        broadcaster.tripEnded(1, 10);
        broadcaster.flushLocations();

        List<LiveEvent> sent = sent(2);
        assertThat(sent.get(0).type()).isEqualTo("TRIP_ENDED");
        assertThat(sent.get(1).buses()).extracting(BusLiveView::busId).containsExactly(2L);
    }

    @Test
    void 버스가_많으면_메시지를_나눠_보낸다() {
        int buses = LiveBroadcaster.MAX_BUSES_PER_MESSAGE * 2 + 1;
        for (int i = 1; i <= buses; i++) {
            broadcaster.location(view(i, i, 1_000));
        }

        broadcaster.flushLocations();

        List<LiveEvent> sent = sent(3);
        assertThat(sent).allSatisfy(e -> assertThat(e.buses()).hasSizeLessThanOrEqualTo(
                LiveBroadcaster.MAX_BUSES_PER_MESSAGE));
        assertThat(sent.stream().mapToInt(e -> e.buses().size()).sum()).isEqualTo(buses);
    }

    private List<LiveEvent> sent(int expectedMessages) {
        ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(expectedMessages)).convertAndSend(eq(LiveBroadcaster.TOPIC), payloads.capture());
        return payloads.getAllValues().stream().map(LiveEvent.class::cast).toList();
    }

    private static BusLiveView view(long busId, long tripId, long recordedAtMs) {
        return new BusLiveView(busId, "셔틀 " + busId, tripId, 1, 35.14, 126.93, null, 100.0, 5.0, "DEFAULT",
                recordedAtMs, recordedAtMs);
    }
}
