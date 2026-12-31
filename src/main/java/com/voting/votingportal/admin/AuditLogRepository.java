package com.voting.votingportal.admin;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    @Query("""
        select a from AuditLog a
        where (:q is null or :q = '' or lower(a.summary) like lower(concat('%', :q, '%'))
               or lower(a.action) like lower(concat('%', :q, '%'))
               or lower(coalesce(a.actorUsername, '')) like lower(concat('%', :q, '%')))
          and (:action is null or :action = '' or a.action = :action)
          and (:actorType is null or :actorType = '' or a.actorType = :actorType)
        order by a.createdAt desc, a.auditId desc
        """)
    Page<AuditLog> search(@Param("q") String q,
                          @Param("action") String action,
                          @Param("actorType") String actorType,
                          Pageable pageable);
}
