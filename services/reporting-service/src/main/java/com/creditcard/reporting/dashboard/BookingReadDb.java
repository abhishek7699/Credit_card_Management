package com.creditcard.reporting.dashboard;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A separate, read-only connection to the booking tables. It signs in as {@code reporting_ro}, a database user
 * that booking-service's migration (V17) grants SELECT on exactly the tables the dashboard reads and nothing
 * else, and the pool itself is read-only too, so a write fails at the database even if code tried one.
 *
 * <p>Not a {@code DataSource} bean on purpose: that would replace the main (settlement) datasource. The pool is
 * opened on first use, so a service without booking data configured still starts.
 */
@Component
public class BookingReadDb {

    private final String url;
    private final String username;
    private final String password;
    private HikariDataSource pool;
    private JdbcTemplate jdbc;

    public BookingReadDb(@Value("${reporting.booking-db.url:}") String url,
                         @Value("${reporting.booking-db.username:reporting_ro}") String username,
                         @Value("${reporting.booking-db.password:}") String password) {
        this.url = url;
        this.username = username;
        this.password = password;
    }

    public synchronized JdbcTemplate jdbc() {
        if (url == null || url.isBlank()) {
            throw new DashboardUnavailableException("Booking data is not configured for reporting");
        }
        if (jdbc == null) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(url);
            config.setUsername(username);
            config.setPassword(password);
            config.setReadOnly(true);
            config.setMaximumPoolSize(3);
            config.setMinimumIdle(0);
            config.setPoolName("booking-read");
            pool = new HikariDataSource(config);
            jdbc = new JdbcTemplate(pool);
        }
        return jdbc;
    }

    @PreDestroy
    synchronized void close() {
        if (pool != null) {
            pool.close();
        }
    }
}
