package com.voting.votingportal;

import java.util.Optional;
import org.springframework.data.jpa.repository.*;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByVoterId(String voterId);

    @Modifying
    @Query("update User u set u.hasVoted = true where u.userId = :id and u.hasVoted = false")
    int markParticipation(long id);

    @Modifying
    @Query(value = "insert into ballots (candidate) values (:candidate)", nativeQuery = true)
    int insertBallot(String candidate);
}
