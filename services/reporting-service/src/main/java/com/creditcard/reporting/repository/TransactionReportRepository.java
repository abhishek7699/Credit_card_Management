package com.creditcard.reporting.repository;

import com.creditcard.reporting.domain.SettlementTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public interface TransactionReportRepository
        extends JpaRepository<SettlementTransaction, String>,
                JpaSpecificationExecutor<SettlementTransaction> {

    /** Total refunded to one merchant's cardholders with a refund time in [from, to). Zero when none. */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM SettlementTransaction t "
            + "WHERE t.merchantId = :merchantId AND t.status = 'REFUNDED' "
            + "AND t.refundedAt >= :from AND t.refundedAt < :to")
    BigDecimal sumRefunds(@Param("merchantId") String merchantId, @Param("from") Instant from, @Param("to") Instant to);

    /** Refund totals per merchant with a refund time in [from, to): rows of {merchantId, total}. */
    @Query("SELECT t.merchantId, SUM(t.amount) FROM SettlementTransaction t "
            + "WHERE t.status = 'REFUNDED' AND t.refundedAt >= :from AND t.refundedAt < :to "
            + "GROUP BY t.merchantId")
    List<Object[]> sumRefundsByMerchant(@Param("from") Instant from, @Param("to") Instant to);
}
