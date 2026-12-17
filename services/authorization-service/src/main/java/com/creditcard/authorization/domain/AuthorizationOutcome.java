package com.creditcard.authorization.domain;

public enum AuthorizationOutcome {
    AUTHORIZED, DECLINED, FAILED,
    /** 013: an AUTHORIZED deduction whose credit was given back after its transaction timed out. */
    RELEASED,
    /** An AUTHORIZED deduction whose credit was given back because the settled payment was refunded. */
    REFUNDED;

    public boolean isApproved() {
        return this == AUTHORIZED;
    }
}
