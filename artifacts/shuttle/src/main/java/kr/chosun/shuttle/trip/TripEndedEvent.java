package kr.chosun.shuttle.trip;

/** 운행이 종료됐음을 알리는 애플리케이션 이벤트(시뮬레이터가 자기 차량을 정리하는 데 쓴다). */
public record TripEndedEvent(long tripId, long busId, String reason) {
}
