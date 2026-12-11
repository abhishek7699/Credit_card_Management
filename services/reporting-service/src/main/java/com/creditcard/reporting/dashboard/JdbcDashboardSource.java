package com.creditcard.reporting.dashboard;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * The dashboard's queries. Booking figures come through {@link BookingReadDb} (read-only user), fees through
 * the service's own settlement datasource. Only SELECTs: nothing here, or in the grants behind it, can write.
 */
@Repository
public class JdbcDashboardSource implements DashboardSource {

    /** Only a bill that was paid counts: one charged through an AUTHORIZED attempt, or a zero-balance checkout (no attempt). */
    private static final String PAID_BILL_JOIN = """
            JOIN checkout_bills b ON b.booking_id = bk.id
                 AND (b.attempt_id IS NULL
                      OR b.attempt_id IN (SELECT a.id FROM checkout_payment_attempts a
                                          WHERE a.booking_id = bk.id AND a.status = 'AUTHORIZED'))
            JOIN checkout_bill_lines l ON l.bill_id = b.id
            """;

    private final BookingReadDb bookingDb;
    private final JdbcTemplate settlementJdbc;

    public JdbcDashboardSource(BookingReadDb bookingDb, @Qualifier("jdbcTemplate") JdbcTemplate settlementJdbc) {
        this.bookingDb = bookingDb;
        this.settlementJdbc = settlementJdbc;
    }

    @Override
    public List<SalesDay> salesByDay(LocalDate from, LocalDate to) {
        String sql = """
                SELECT bk.check_out AS day,
                       COUNT(DISTINCT bk.id) AS sales,
                       COALESCE(SUM(CASE WHEN l.is_tax THEN 0 ELSE l.amount END), 0) AS excl_tax,
                       COALESCE(SUM(CASE WHEN l.is_tax THEN l.amount ELSE 0 END), 0) AS tax
                FROM bookings bk
                """ + PAID_BILL_JOIN + """
                WHERE bk.status = 'CHECKED_OUT' AND bk.check_out BETWEEN ? AND ?
                GROUP BY bk.check_out
                """;
        return bookingQuery(() -> bookingDb.jdbc().query(sql,
                (rs, i) -> new SalesDay(rs.getDate("day").toLocalDate(), rs.getLong("sales"),
                        rs.getBigDecimal("excl_tax"), rs.getBigDecimal("tax")),
                Date.valueOf(from), Date.valueOf(to)));
    }

    @Override
    public List<Stay> staysOverlapping(LocalDate from, LocalDate to) {
        // A guest is identified by name, ID last 4 and date of birth together (older bookings lack the last two).
        String sql = """
                SELECT lower(first_name) || '|' || lower(last_name) || '|' || COALESCE(gov_id_last4, '')
                       || '|' || COALESCE(CAST(date_of_birth AS VARCHAR), '') AS guest_key,
                       check_in, check_out
                FROM bookings
                WHERE status IN ('CONFIRMED', 'CHECKED_IN', 'CHECKOUT_PENDING', 'CHECKED_OUT')
                  AND check_in <= ? AND check_out >= ?
                """;
        return bookingQuery(() -> bookingDb.jdbc().query(sql,
                (rs, i) -> new Stay(rs.getString("guest_key"), rs.getDate("check_in").toLocalDate(),
                        rs.getDate("check_out").toLocalDate()),
                Date.valueOf(to), Date.valueOf(from)));
    }

    @Override
    public List<FeeDay> feesByDay(LocalDate from, LocalDate to) {
        String sql = """
                SELECT CAST(settled_at AT TIME ZONE 'UTC' AS DATE) AS day, SUM(settlement_fee) AS fees
                FROM settlement_transactions
                WHERE settlement_fee IS NOT NULL AND settled_at >= ? AND settled_at < ?
                GROUP BY CAST(settled_at AT TIME ZONE 'UTC' AS DATE)
                """;
        return settlementJdbc.query(sql,
                (rs, i) -> new FeeDay(rs.getDate("day").toLocalDate(), rs.getBigDecimal("fees")),
                Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC)),
                Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
    }

    private static <T> List<T> bookingQuery(java.util.function.Supplier<List<T>> query) {
        try {
            return query.get();
        } catch (DashboardUnavailableException e) {
            throw e;
        } catch (org.springframework.dao.DataAccessException | com.zaxxer.hikari.pool.HikariPool.PoolInitializationException e) {
            throw new DashboardUnavailableException("Booking data is not available right now");
        }
    }
}
