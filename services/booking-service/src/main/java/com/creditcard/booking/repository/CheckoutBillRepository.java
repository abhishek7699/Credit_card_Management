package com.creditcard.booking.repository;

import com.creditcard.booking.domain.CheckoutBill;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CheckoutBillRepository extends JpaRepository<CheckoutBill, UUID> {

    /** The bill of a stay that was paid: charged through an AUTHORIZED or LATE_AUTHORIZED attempt, or with no attempt at all
     *  (a zero-balance checkout). The newest one if there is somehow more than one. */
    @org.springframework.data.jpa.repository.Query("""
            select b from CheckoutBill b
            where b.bookingId = :bookingId
              and (b.attemptId is null
                   or b.attemptId in (select a.id from CheckoutPaymentAttempt a
                                       where a.bookingId = :bookingId
                                         and a.status = com.creditcard.booking.domain.CheckoutAttemptStatus.AUTHORIZED))
            order by b.createdAt desc
            limit 1
            """)
    Optional<CheckoutBill> findPaidBillForBooking(@org.springframework.data.repository.query.Param("bookingId") UUID bookingId);
}
