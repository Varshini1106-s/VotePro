package com.voting.votingportal.admin;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VoterParticipationRepository extends JpaRepository<VoterParticipation, Long> {
    boolean existsByElectionIdAndUserId(Long electionId, Long userId);
    long countByElectionId(Long electionId);
    List<VoterParticipation> findByElectionId(Long electionId);
    List<VoterParticipation> findByUserId(Long userId);
}
