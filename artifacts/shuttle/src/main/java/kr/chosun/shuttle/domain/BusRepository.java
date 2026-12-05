package kr.chosun.shuttle.domain;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface BusRepository extends JpaRepository<Bus, Long> {

    List<Bus> findAllByOrderByNameAsc();

    List<Bus> findByActiveTrueAndSimulatedFalseOrderByNameAsc();

    List<Bus> findByActiveTrueAndSimulatedTrueOrderByIdAsc();
}
