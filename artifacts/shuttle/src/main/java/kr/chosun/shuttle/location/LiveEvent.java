package kr.chosun.shuttle.location;

/** /topic/buses 로 나가는 메시지. type에 따라 필요한 필드만 채운다. */
public record LiveEvent(String type, long serverTimeMs, BusLiveView bus, Long busId, Long tripId) {

    public static LiveEvent location(long now, BusLiveView bus) {
        return new LiveEvent("LOCATION", now, bus, bus.busId(), bus.tripId());
    }

    public static LiveEvent tripStarted(long now, BusLiveView bus) {
        return new LiveEvent("TRIP_STARTED", now, bus, bus.busId(), bus.tripId());
    }

    public static LiveEvent tripEnded(long now, long busId, long tripId) {
        return new LiveEvent("TRIP_ENDED", now, null, busId, tripId);
    }

    public static LiveEvent routesChanged(long now) {
        return new LiveEvent("ROUTES_CHANGED", now, null, null, null);
    }
}
