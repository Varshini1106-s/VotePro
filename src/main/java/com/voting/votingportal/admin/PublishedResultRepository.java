package com.voting.votingportal.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PublishedResultRepository extends JpaRepository<PublishedResult, Long> {
    Optional<PublishedResult> findTopByElectionIdOrderByVersionDesc(Long electionId);
    Optional<PublishedResult> findTopByElectionIdAndStatusOrderByVersionDesc(Long electionId, String status);
    List<PublishedResult> findByElectionIdOrderByVersionDesc(Long electionId);
    boolean existsByElectionId(Long electionId);
}
