package com.creditcard.booking.integration;

import com.creditcard.booking.integration.support.CockroachTestContainer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V17 against a real CockroachDB: the {@code reporting_ro} user reporting-service signs in as can read exactly the
 * four tables the dashboard needs, and can neither write to them nor read any other booking table.
 */
@Testcontainers
class ReportingAccessMigrationIT {

    @Container
    static GenericContainer<?> cockroach = CockroachTestContainer.newContainer();

    private static Connection connectAs(String user) throws SQLException {
        return DriverManager.getConnection(CockroachTestContainer.jdbcUrl(cockroach), user, "");
    }

    @Test
    void reportingUserCanReadTheDashboardTablesAndNothingElse() throws SQLException {
        Flyway.configure()
                .dataSource(CockroachTestContainer.jdbcUrl(cockroach), "root", "")
                .schemas("booking_service")
                .createSchemas(true)
                .load()
                .migrate();

        try (Connection c = connectAs("reporting_ro"); Statement s = c.createStatement()) {
            for (String table : new String[] {"bookings", "checkout_bills", "checkout_bill_lines", "checkout_payment_attempts"}) {
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM booking_service." + table)) {
                    assertThat(rs.next()).as("can read %s", table).isTrue();
                }
            }
            assertThatThrownBy(() -> s.executeUpdate("DELETE FROM booking_service.bookings"))
                    .as("cannot delete from bookings").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> s.executeUpdate("UPDATE booking_service.checkout_bills SET subtotal = 0"))
                    .as("cannot update bills").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> s.executeUpdate(
                    "INSERT INTO booking_service.checkout_bill_lines (bill_id, position, cost_code, description, amount, is_tax) "
                            + "VALUES (gen_random_uuid(), 0, 'X', 'x', 1, false)"))
                    .as("cannot insert bill lines").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> s.executeQuery("SELECT count(*) FROM booking_service.rooms"))
                    .as("cannot read rooms").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> s.executeQuery("SELECT count(*) FROM booking_service.charges"))
                    .as("cannot read charges").isInstanceOf(SQLException.class);
        }
    }
}
