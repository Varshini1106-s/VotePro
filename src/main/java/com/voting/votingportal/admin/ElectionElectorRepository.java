package com.voting.votingportal.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ElectionElectorRepository extends JpaRepository<ElectionElector, Long> {
    List<ElectionElector> findByElectionIdOrderByElectorIdAsc(Long electionId);
    long countByElectionId(Long electionId);
    long countByElectionIdAndApprovalStatus(Long electionId, String approvalStatus);
    void deleteByElectionId(Long electionId);
    Optional<ElectionElector> findByElectionIdAndUserId(Long electionId, Long userId);
    Optional<ElectionElector> findByElectionIdAndVoterIdIgnoreCase(Long electionId, String voterId);
    Optional<ElectionElector> findByElectionIdAndAadharId(Long electionId, String aadharId);
    List<ElectionElector> findByVoterIdIgnoreCaseAndUserIdIsNull(String voterId);
    List<ElectionElector> findByAadharIdAndUserIdIsNull(String aadharId);
    List<ElectionElector> findByUserId(Long userId);

    @Query("""
        select ee from ElectionElector ee
        where ee.electionId = :electionId
          and (:q is null or :q = '' or lower(ee.fullName) like lower(concat('%', :q, '%'))
               or lower(ee.voterId) like lower(concat('%', :q, '%')))
          and (:status is null or :status = '' or ee.approvalStatus = :status)
        order by ee.electorId desc
        """)
    Page<ElectionElector> search(@Param("electionId") Long electionId,
                                 @Param("q") String q,
                                 @Param("status") String status,
                                 Pageable pageable);
}
