package com.voting.votingportal.admin;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ElectionRepository extends JpaRepository<Election, Long> {
    List<Election> findAllByOrderByElectionIdDesc();
    Optional<Election> findFirstByStatusOrderByElectionIdAsc(String status);
    List<Election> findByStatusInOrderByElectionIdDesc(List<String> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Election e where e.electionId = :id")
    Optional<Election> findByIdForUpdate(@Param("id") Long id);
}
