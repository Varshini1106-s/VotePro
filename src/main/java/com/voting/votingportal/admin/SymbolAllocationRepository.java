package com.voting.votingportal.admin;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SymbolAllocationRepository extends JpaRepository<SymbolAllocation, Long> {
    List<SymbolAllocation> findTop50ByElectionIdOrderByCreatedAtDesc(Long electionId);
    List<SymbolAllocation> findTop50ByOrderByCreatedAtDesc();
    void deleteByElectionId(Long electionId);
}
