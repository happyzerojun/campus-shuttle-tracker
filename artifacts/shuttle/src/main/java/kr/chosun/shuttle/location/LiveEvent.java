package kr.chosun.shuttle.location;

import java.util.List;

/**
 * /topic/buses 로 나가는 메시지. type에 따라 필요한 필드만 채운다.
 *
 * @param bus   TRIP_STARTED: 방금 운행을 시작한 버스
 * @param buses LOCATIONS: 직전 방송 이후 위치가 바뀐 버스들(버스당 최신 1건)
 */
public record LiveEvent(String type, long serverTimeMs, BusLiveView bus, List<BusLiveView> buses, Long busId,
        Long tripId) {

    public static LiveEvent locations(long now, List<BusLiveView> buses) {
        return new LiveEvent("LOCATIONS", now, null, buses, null, null);
    }

    public static LiveEvent tripStarted(long now, BusLiveView bus) {
        return new LiveEvent("TRIP_STARTED", now, bus, null, bus.busId(), bus.tripId());
    }

    public static LiveEvent tripEnded(long now, long busId, long tripId) {
        return new LiveEvent("TRIP_ENDED", now, null, null, busId, tripId);
    }

    public static LiveEvent routesChanged(long now) {
        return new LiveEvent("ROUTES_CHANGED", now, null, null, null, null);
    }
}
