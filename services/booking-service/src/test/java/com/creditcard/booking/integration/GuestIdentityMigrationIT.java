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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V14/V15 against a real CockroachDB, run the way a deployment would hit them: the database is at V13
 * with bookings already in it, then the new migrations run. Old names are split on the first space,
 * old rows keep a null ID/date of birth, guest_name is gone, and the column only accepts 4 letters/digits.
 */
@Testcontainers
class GuestIdentityMigrationIT {

    @Container
    static GenericContainer<?> cockroach = CockroachTestContainer.newContainer();

    private static Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(CockroachTestContainer.jdbcUrl(cockroach), "root", "")
                .schemas("booking_service")
                .createSchemas(true)
                .target(target)
                .load();
    }

    @Test
    void existingBookingsAreSplitAndNewRulesApply() throws SQLException {
        flyway("13").migrate();

        Map<UUID, String> oldNames = new LinkedHashMap<>();
        try (Connection c = DriverManager.getConnection(CockroachTestContainer.jdbcUrl(cockroach), "root", "");
             Statement s = c.createStatement()) {
            String roomId;
            try (ResultSet rs = s.executeQuery("SELECT id FROM booking_service.rooms LIMIT 1")) {
                rs.next();
                roomId = rs.getString(1);
            }
            for (String name : new String[]{"Jane Candy-Smith", "Cher", "  Mary Jane Watson  "}) {
                UUID id = UUID.randomUUID();
                oldNames.put(id, name);
                s.executeUpdate("INSERT INTO booking_service.bookings (id, room_id, guest_name, check_in, check_out, status) "
                        + "VALUES ('" + id + "', '" + roomId + "', '" + name + "', '2026-11-01', '2026-11-03', 'CONFIRMED')");
            }
        }

        flyway("latest").migrate();

        try (Connection c = DriverManager.getConnection(CockroachTestContainer.jdbcUrl(cockroach), "root", "");
             Statement s = c.createStatement()) {
            Map<String, String[]> split = new LinkedHashMap<>();
            try (ResultSet rs = s.executeQuery("SELECT first_name, last_name, gov_id_last4, date_of_birth "
                    + "FROM booking_service.bookings ORDER BY first_name")) {
                while (rs.next()) {
                    assertThat(rs.getString("gov_id_last4")).as("old rows have no ID").isNull();
                    assertThat(rs.getDate("date_of_birth")).as("old rows have no date of birth").isNull();
                    split.put(rs.getString("first_name"), new String[]{rs.getString("last_name")});
                }
            }
            assertThat(split.get("Jane")[0]).isEqualTo("Candy-Smith");
            assertThat(split.get("Mary")[0]).isEqualTo("Jane Watson");
            assertThat(split.get("Cher")[0]).isEqualTo("-");
            assertThat(split).hasSize(oldNames.size());

            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM information_schema.columns "
                    + "WHERE table_schema = 'booking_service' AND table_name = 'bookings' AND column_name = 'guest_name'")) {
                rs.next();
                assertThat(rs.getInt(1)).as("guest_name is dropped").isZero();
            }

            String roomId;
            try (ResultSet rs = s.executeQuery("SELECT id FROM booking_service.rooms LIMIT 1")) {
                rs.next();
                roomId = rs.getString(1);
            }
            String insert = "INSERT INTO booking_service.bookings (room_id, first_name, last_name, gov_id_last4, check_in, check_out, status) "
                    + "VALUES ('" + roomId + "', 'Jane', 'Doe', '%s', '2026-11-01', '2026-11-03', 'CONFIRMED')";
            s.executeUpdate(insert.formatted("ab12"));
            for (String bad : new String[]{"123", "12345", "12-4"}) {
                assertThatThrownBy(() -> s.executeUpdate(insert.formatted(bad)))
                        .as("gov_id_last4 '%s' is refused", bad).isInstanceOf(SQLException.class);
            }
            assertThatThrownBy(() -> s.executeUpdate(
                    "INSERT INTO booking_service.bookings (room_id, first_name, check_in, check_out, status) VALUES ('"
                            + roomId + "', 'Jane', '2026-11-01', '2026-11-03', 'CONFIRMED')"))
                    .as("last_name is required").isInstanceOf(SQLException.class);
        }
    }
}
