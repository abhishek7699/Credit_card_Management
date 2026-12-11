package com.creditcard.booking.repository;

import com.creditcard.booking.domain.CheckoutBillLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CheckoutBillLineRepository extends JpaRepository<CheckoutBillLine, UUID> {

    List<CheckoutBillLine> findByBillIdOrderByPositionAsc(UUID billId);
}
