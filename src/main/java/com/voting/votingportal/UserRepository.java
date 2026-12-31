package com.voting.votingportal;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByVoterId(String voterId);
    Optional<User> findByVoterIdIgnoreCase(String voterId);
    Optional<User> findByAadharId(String aadharId);

    @Modifying
    @Query("update User u set u.hasVoted = true where u.userId = :id and u.hasVoted = false")
    int markParticipation(long id);

    @Modifying
    @Query(value = "insert into ballots (candidate) values (:candidate)", nativeQuery = true)
    int insertBallot(String candidate);

    @Modifying
    @Query(value = "insert into ballots (candidate, election_id, candidate_id) values (:candidate, :electionId, :candidateId)", nativeQuery = true)
    int insertElectionBallot(@Param("candidate") String candidate, @Param("electionId") long electionId, @Param("candidateId") Long candidateId);

    long countByEligibilityStatusAndAccountStatus(String eligibilityStatus, String accountStatus);

    long countByHasVotedTrue();

    @Query("""
        select u from User u
        where (:q is null or :q = '' or lower(u.name) like lower(concat('%', :q, '%'))
               or lower(u.voterId) like lower(concat('%', :q, '%')))
          and (:eligibility is null or :eligibility = '' or u.eligibilityStatus = :eligibility)
          and (:account is null or :account = '' or u.accountStatus = :account)
          and (:voted is null or u.hasVoted = :voted)
        """)
    Page<User> searchVoters(@Param("q") String q,
                            @Param("eligibility") String eligibility,
                            @Param("account") String account,
                            @Param("voted") Boolean voted,
                            Pageable pageable);

    List<User> findByUserIdIn(List<Long> userIds);
}
