package com.creditcard.settlement.repository;

import com.creditcard.settlement.domain.SettlementTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface SettlementTransactionRepository extends JpaRepository<SettlementTransaction, UUID> {

    List<SettlementTransaction> findByStatus(String status);

    /** AUTHORIZED to VOIDED, only while it is still AUTHORIZED (a settled payment is never voided here). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE SettlementTransaction t SET t.status = 'VOIDED' WHERE t.transactionId = :id AND t.status = 'AUTHORIZED'")
    int markVoided(@Param("id") UUID id);

    /** SETTLED to REFUNDED, only while it is still SETTLED. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE SettlementTransaction t SET t.status = 'REFUNDED', t.refundedAt = :now "
            + "WHERE t.transactionId = :id AND t.status = 'SETTLED'")
    int markRefunded(@Param("id") UUID id, @Param("now") Instant now);
}
