package kr.chosun.shuttle.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface TripRepository extends JpaRepository<Trip, Long> {

    String OPEN_TRIP_SELECT = "select new kr.chosun.shuttle.domain.OpenTrip("
            + "t.id, b.id, b.name, r.id, r.name, t.startedAt) from Trip t join t.bus b join t.route r ";

    @Query(OPEN_TRIP_SELECT + "where b.id = :busId and t.endedAt is null")
    Optional<OpenTrip> findOpenByBusId(@Param("busId") Long busId);

    @Query(OPEN_TRIP_SELECT + "where t.id = :tripId and t.endedAt is null")
    Optional<OpenTrip> findOpenById(@Param("tripId") Long tripId);

    @Query(OPEN_TRIP_SELECT + "where t.endedAt is null and b.simulated = true")
    List<OpenTrip> findOpenOfSimulatedBuses();

    /** 열린 운행만 종료한다. 이미 종료됐으면 0을 돌려준다(중복 종료 요청에 안전). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("update Trip t set t.endedAt = :now, t.endReason = :reason where t.id = :id and t.endedAt is null")
    int endIfOpen(@Param("id") Long id, @Param("now") Instant now, @Param("reason") String reason);

    boolean existsByBusId(Long busId);

    boolean existsByRouteId(Long routeId);
}
