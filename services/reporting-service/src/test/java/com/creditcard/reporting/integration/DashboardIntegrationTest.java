package com.creditcard.reporting.integration;

import com.creditcard.reporting.dashboard.BookingReadDb;
import com.creditcard.reporting.dashboard.DashboardResponse;
import com.creditcard.reporting.domain.SettlementTransaction;
import com.creditcard.reporting.repository.TransactionReportRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The dashboard against a real database, with booking tables read through the read-only {@code reporting_ro} user
 * (granted SELECT on four tables only, as booking-service's V17 migration does), plus settlement fees from the
 * service's own datasource. Dec 1..3 sample: see the comments by each insert.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
class DashboardIntegrationTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:15");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("reporting.booking-db.url", postgres::getJdbcUrl);
        registry.add("reporting.booking-db.username", () -> "reporting_ro");
        registry.add("reporting.booking-db.password", () -> "ro-test-password");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TransactionReportRepository txRepository;

    @Autowired
    private BookingReadDb bookingReadDb;

    @BeforeAll
    static void createBookingTables() throws SQLException {
        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS bookings (id UUID PRIMARY KEY, first_name VARCHAR(100) NOT NULL, "
                    + "last_name VARCHAR(100) NOT NULL, gov_id_last4 VARCHAR(4), date_of_birth DATE, "
                    + "check_in DATE NOT NULL, check_out DATE NOT NULL, status VARCHAR(20) NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS checkout_payment_attempts (id UUID PRIMARY KEY, booking_id UUID NOT NULL, "
                    + "status VARCHAR(20) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now())");
            s.execute("CREATE TABLE IF NOT EXISTS checkout_bills (id UUID PRIMARY KEY, booking_id UUID NOT NULL, attempt_id UUID, "
                    + "created_at TIMESTAMPTZ NOT NULL DEFAULT now())");
            s.execute("CREATE TABLE IF NOT EXISTS checkout_bill_lines (id UUID PRIMARY KEY, bill_id UUID NOT NULL, "
                    + "position INT NOT NULL, cost_code VARCHAR(30) NOT NULL, amount DECIMAL(10,2) NOT NULL, is_tax BOOLEAN NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS rooms (id UUID PRIMARY KEY, room_number VARCHAR(10))");
            s.execute("DO $$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'reporting_ro') THEN "
                    + "CREATE ROLE reporting_ro LOGIN PASSWORD 'ro-test-password'; END IF; END $$");
            s.execute("GRANT SELECT ON bookings, checkout_payment_attempts, checkout_bills, checkout_bill_lines TO reporting_ro");
        }
    }

    @BeforeEach
    void seed() throws SQLException {
        txRepository.deleteAll();
        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement s = c.createStatement()) {
            s.execute("TRUNCATE bookings, checkout_payment_attempts, checkout_bills, checkout_bill_lines");

            // B1: Jane Doe, checked out Dec 2, one paid bill. Non-tax 238.00 + 4.76 + 24.50 = 267.26, tax 16.04 (6% of 267.26) + 14.28 = 30.32.
            booking(s, "b1", "Jane", "Doe", "1234", "1990-05-17", "2026-11-30", "2026-12-02", "CHECKED_OUT");
            attempt(s, "a1", "b1", "AUTHORIZED", "2026-12-02T15:00:00Z");
            bill(s, "bill1", "b1", "a1", new String[][] {
                    {"ROOM", "238.00", "f"}, {"SVC", "4.76", "f"}, {"EXTRA_MINIBAR", "24.50", "f"},
                    {"TAX_SALES", "16.04", "t"}, {"TAX_OCC", "14.28", "t"}});

            // B2: John Smith, an EARLY checkout: planned to leave Dec 5, paid on Dec 2, so he counts on Dec 2. A bill charged through a DECLINED attempt (must not count) and the paid one.
            booking(s, "b2", "John", "Smith", "5678", "1985-01-01", "2026-12-01", "2026-12-05", "CHECKED_OUT");
            attempt(s, "a2-declined", "b2", "DECLINED", "2026-12-02T09:00:00Z");
            bill(s, "bill2-declined", "b2", "a2-declined", new String[][] {{"ROOM", "999.00", "f"}, {"TAX_OCC", "99.00", "t"}});
            attempt(s, "a2", "b2", "AUTHORIZED", "2026-12-02T16:00:00Z");
            bill(s, "bill2", "b2", "a2", new String[][] {{"ROOM", "120.00", "f"}, {"TAX_OCC", "7.20", "t"}});

            // B3: Jane Doe again (same guest), confirmed, Dec 2 - Dec 4: a stay, not a sale.
            booking(s, "b3", "jane", "DOE", "1234", "1990-05-17", "2026-12-02", "2026-12-04", "CONFIRMED");
            // B4: cancelled stay in range: not a guest. B5: checked out after the range: not in it.
            booking(s, "b4", "Ghost", "Guest", "0000", "1970-01-01", "2026-12-01", "2026-12-03", "CANCELLED");
            booking(s, "b5", "Late", "Leaver", "4321", "1999-09-09", "2026-12-08", "2026-12-10", "CHECKED_OUT");
            attempt(s, "a5", "b5", "AUTHORIZED", "2026-12-08T10:00:00Z");
            bill(s, "bill5", "b5", "a5", new String[][] {{"ROOM", "500.00", "f"}, {"TAX_OCC", "30.00", "t"}});
        }
        // Fees: Dec 2 3.20 + 1.10; Dec 4 9.99 (outside the range); one settled transaction with no fee.
        fee("t1", "3.20", Instant.parse("2026-12-02T10:00:00Z"));
        fee("t2", "1.10", Instant.parse("2026-12-02T23:30:00Z"));
        fee("t3", "9.99", Instant.parse("2026-12-04T00:00:00Z"));
        fee("t4", null, Instant.parse("2026-12-02T12:00:00Z"));
        // Refunds: Dec 2 40.00 (in the range, negative revenue) and Dec 9 15.00 (outside it).
        // A voided payment on Dec 2: never counted anywhere, even with a stray fee on the row.
        refunded("t5", "40.00", Instant.parse("2026-12-02T11:00:00Z"));
        refunded("t6", "15.00", Instant.parse("2026-12-09T11:00:00Z"));
        voided("t7", "250.00", Instant.parse("2026-12-02T13:00:00Z"));
    }

    @Test
    void theDashboardMatchesTheSeededData() {
        ResponseEntity<DashboardResponse> response = restTemplate.getForEntity(
                "/internal/reporting/dashboard?from=2026-12-01&to=2026-12-03", DashboardResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        DashboardResponse r = response.getBody();
        assertThat(r).isNotNull();
        assertThat(r.guestCount()).isEqualTo(2);                                  // Jane (two stays, one guest) and John
        assertThat(r.salesCount()).isEqualTo(2);                                  // B1 and B2; the declined bill and B5 do not count
        assertThat(r.revenueExclTax()).isEqualByComparingTo("387.26");            // 267.26 + 120.00
        assertThat(r.taxCollected()).isEqualByComparingTo("37.52");               // 30.32 + 7.20
        assertThat(r.refunds()).isEqualByComparingTo("-40.00");                   // t5 only; t6 is outside the range
        assertThat(r.revenueInclTax()).isEqualByComparingTo("384.78");            // 424.78 - 40.00
        assertThat(r.expenditure()).isEqualByComparingTo("4.30");                 // 3.20 + 1.10; the voided row adds nothing
        assertThat(r.netSales()).isEqualByComparingTo("342.96");                  // 387.26 - 4.30 - 40.00
        assertThat(r.daily()).hasSize(3);
        DashboardResponse.Day dec2 = r.daily().get(1);
        assertThat(dec2.salesCount()).isEqualTo(2);
        assertThat(dec2.guestCount()).isEqualTo(2);
        assertThat(dec2.expenditure()).isEqualByComparingTo("4.30");
        assertThat(dec2.refunds()).isEqualByComparingTo("-40.00");
        assertThat(r.daily().get(0).refunds()).isEqualByComparingTo("0.00");
        assertThat(r.daily().get(0).salesCount()).isZero();
    }

    /** B2 planned to leave Dec 5 but paid on Dec 2: the sale is on Dec 2 and not on its planned check-out date. */
    @Test
    void anEarlyCheckoutCountsOnTheDayItWasPaid_notOnThePlannedCheckoutDate() {
        DashboardResponse onPlannedDate = restTemplate.getForEntity(
                "/internal/reporting/dashboard?from=2026-12-05&to=2026-12-05", DashboardResponse.class).getBody();
        DashboardResponse onPaidDate = restTemplate.getForEntity(
                "/internal/reporting/dashboard?from=2026-12-02&to=2026-12-02", DashboardResponse.class).getBody();

        assertThat(onPlannedDate).isNotNull();
        assertThat(onPlannedDate.salesCount()).isZero();
        assertThat(onPaidDate).isNotNull();
        assertThat(onPaidDate.salesCount()).isEqualTo(2);                          // B1 and the early checkout B2
        assertThat(onPaidDate.revenueExclTax()).isEqualByComparingTo("387.26");
    }

    @Test
    void aRangeWithNothingInItIsZeros() {
        DashboardResponse r = restTemplate.getForObject(
                "/internal/reporting/dashboard?from=2026-06-01&to=2026-06-02", DashboardResponse.class);

        assertThat(r).isNotNull();
        assertThat(r.guestCount()).isZero();
        assertThat(r.revenueInclTax()).isEqualByComparingTo("0.00");
    }

    @Test
    void anOverlongOrBackwardsRangeIs400() {
        assertThat(restTemplate.getForEntity("/internal/reporting/dashboard?from=2026-01-01&to=2027-12-31", String.class)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(restTemplate.getForEntity("/internal/reporting/dashboard?from=2026-12-03&to=2026-12-01", String.class)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void theBookingConnectionCannotWrite_orReadAnythingBeyondItsGrants() {
        var jdbc = bookingReadDb.jdbc();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings", Long.class)).isEqualTo(5L);   // it can read
        assertThatThrownBy(() -> jdbc.update("DELETE FROM bookings")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE checkout_bills SET booking_id = booking_id")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO checkout_payment_attempts (id, booking_id, status) VALUES (?, ?, 'X')",
                UUID.randomUUID(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.queryForObject("SELECT count(*) FROM rooms", Long.class)).isInstanceOf(DataAccessException.class);
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes());
    }

    private static void booking(Statement s, String key, String first, String last, String last4, String dob,
                                String in, String out, String status) throws SQLException {
        s.execute("INSERT INTO bookings VALUES ('" + id(key) + "', '" + first + "', '" + last + "', '" + last4 + "', '" + dob
                + "', '" + in + "', '" + out + "', '" + status + "')");
    }

    /** {@code chargedAt} is when the attempt reached its status (updated_at): the moment the card was charged. */
    private static void attempt(Statement s, String key, String bookingKey, String status, String chargedAt) throws SQLException {
        s.execute("INSERT INTO checkout_payment_attempts (id, booking_id, status, created_at, updated_at) VALUES ('" + id(key)
                + "', '" + id(bookingKey) + "', '" + status + "', '" + chargedAt + "', '" + chargedAt + "')");
    }

    private static void bill(Statement s, String key, String bookingKey, String attemptKey, String[][] lines) throws SQLException {
        s.execute("INSERT INTO checkout_bills (id, booking_id, attempt_id) VALUES ('" + id(key) + "', '" + id(bookingKey)
                + "', '" + id(attemptKey) + "')");
        int position = 0;
        for (String[] line : lines) {
            s.execute("INSERT INTO checkout_bill_lines VALUES ('" + UUID.randomUUID() + "', '" + id(key) + "', " + position++
                    + ", '" + line[0] + "', " + line[1] + ", " + ("t".equals(line[2]) ? "true" : "false") + ")");
        }
    }

    private void refunded(String transactionId, String amount, Instant refundedAt) {
        SettlementTransaction tx = row(transactionId, amount, "REFUNDED", refundedAt);
        tx.setRefundedAt(refundedAt);
        txRepository.save(tx);
    }

    /** A voided payment: never settled, but given a settled_at and a fee here to prove status alone keeps it out. */
    private void voided(String transactionId, String amount, Instant at) {
        SettlementTransaction tx = row(transactionId, amount, "VOIDED", at);
        tx.setSettledAt(at);
        tx.setSettlementFee(new BigDecimal("7.77"));
        txRepository.save(tx);
    }

    private static SettlementTransaction row(String transactionId, String amount, String status, Instant at) {
        SettlementTransaction tx = new SettlementTransaction();
        tx.setTransactionId(transactionId);
        tx.setMerchantId("HOTEL-001");
        tx.setCardToken("tok");
        tx.setMaskedCardNumber("4111-****-****-1111");
        tx.setAmount(new BigDecimal(amount));
        tx.setCurrencyCode("USD");
        tx.setStatus(status);
        tx.setAuthorizedAt(at);
        tx.setCreatedAt(Instant.now());
        return tx;
    }

    private void fee(String transactionId, String fee, Instant settledAt) {
        SettlementTransaction tx = new SettlementTransaction();
        tx.setTransactionId(transactionId);
        tx.setMerchantId("HOTEL-001");
        tx.setCardToken("tok");
        tx.setMaskedCardNumber("4111-****-****-1111");
        tx.setAmount(new BigDecimal("100.00"));
        tx.setCurrencyCode("USD");
        tx.setStatus("SETTLED");
        tx.setAuthorizedAt(settledAt);
        tx.setSettledAt(settledAt);
        tx.setSettlementFee(fee == null ? null : new BigDecimal(fee));
        tx.setCreatedAt(Instant.now());
        txRepository.save(tx);
    }
}
