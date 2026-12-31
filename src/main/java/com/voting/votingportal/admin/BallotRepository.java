package com.voting.votingportal.admin;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BallotRepository extends JpaRepository<Ballot, Long> {
    long countByElectionId(Long electionId);
    long countByElectionIdAndCandidateId(Long electionId, Long candidateId);
    long countByElectionIdAndCandidate(Long electionId, String candidate);

    @Query("select b.candidate, count(b) from Ballot b where b.electionId = :electionId group by b.candidate")
    List<Object[]> countGroupedByCandidate(@Param("electionId") Long electionId);

    @Query("select b.candidateId, b.candidate, count(b) from Ballot b where b.electionId = :electionId group by b.candidateId, b.candidate")
    List<Object[]> countGroupedByCandidateIdAndName(@Param("electionId") Long electionId);
}
