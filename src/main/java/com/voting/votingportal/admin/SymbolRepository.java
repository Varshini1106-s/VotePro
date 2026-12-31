package com.voting.votingportal.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SymbolRepository extends JpaRepository<Symbol, Long> {
    List<Symbol> findAllByOrderBySymbolIdAsc();
    Optional<Symbol> findByCodeIgnoreCase(String code);
    Optional<Symbol> findByNameIgnoreCase(String name);
}
