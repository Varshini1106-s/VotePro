package com.voting.votingportal.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CandidateRepository extends JpaRepository<Candidate, Long> {
    List<Candidate> findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(Long electionId);
    List<Candidate> findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(Long electionId);
    Optional<Candidate> findByElectionIdAndSymbolId(Long electionId, Long symbolId);
    long countByElectionId(Long electionId);
    long countByElectionIdAndActiveTrue(Long electionId);
    void deleteByElectionId(Long electionId);
    boolean existsBySymbolId(Long symbolId);

    @Query("""
        select c from Candidate c
        where c.electionId = :electionId
          and (:q is null or :q = '' or lower(c.name) like lower(concat('%', :q, '%'))
               or lower(c.party) like lower(concat('%', :q, '%')))
          and (:active is null or c.active = :active)
        order by c.displayOrder asc, c.candidateId asc
        """)
    Page<Candidate> search(@Param("electionId") Long electionId,
                           @Param("q") String q,
                           @Param("active") Boolean active,
                           Pageable pageable);
}
