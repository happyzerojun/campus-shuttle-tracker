package kr.chosun.shuttle.domain;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RouteRepository extends JpaRepository<Route, Long> {

    @Query("select distinct r from Route r left join fetch r.stops order by r.name")
    List<Route> findAllWithStops();

    @Query("select r from Route r left join fetch r.stops where r.id = :id")
    Optional<Route> findWithStopsById(@Param("id") Long id);
}
