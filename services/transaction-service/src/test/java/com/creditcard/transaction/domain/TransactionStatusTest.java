package com.creditcard.transaction.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionStatusTest {

    @Test
    void shouldDefineAllFourStatuses() {
        assertThat(TransactionStatus.values()).containsExactlyInAnyOrder(
                TransactionStatus.PENDING,
                TransactionStatus.AUTHORIZED,
                TransactionStatus.DECLINED,
                TransactionStatus.FAILED,
                TransactionStatus.SETTLED,
                TransactionStatus.VOIDED,
                TransactionStatus.REFUNDED
        );
    }

    @Test
    void settledVoidedAndRefundedShouldBeTerminal() {
        assertThat(TransactionStatus.SETTLED.isTerminal()).isTrue();
        assertThat(TransactionStatus.VOIDED.isTerminal()).isTrue();
        assertThat(TransactionStatus.REFUNDED.isTerminal()).isTrue();
    }

    @Test
    void pendingShouldNotBeTerminal() {
        assertThat(TransactionStatus.PENDING.isTerminal()).isFalse();
    }

    @Test
    void authorizedShouldBeTerminal() {
        assertThat(TransactionStatus.AUTHORIZED.isTerminal()).isTrue();
    }

    @Test
    void declinedShouldBeTerminal() {
        assertThat(TransactionStatus.DECLINED.isTerminal()).isTrue();
    }

    @Test
    void failedShouldBeTerminal() {
        assertThat(TransactionStatus.FAILED.isTerminal()).isTrue();
    }
}
