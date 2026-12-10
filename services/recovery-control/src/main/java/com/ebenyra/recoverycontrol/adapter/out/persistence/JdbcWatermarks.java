package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWatermarks implements Watermarks {

    private final JdbcClient jdbc;

    public JdbcWatermarks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void observe(Participant service, long epoch, long counted, Instant now) {
        jdbc.sql("""
                        INSERT INTO service_watermark (service, max_seen, floor_epoch, last_seen)
                        VALUES (:service, :counted, :epoch, :now)
                        ON CONFLICT (service, floor_epoch) DO UPDATE
                            SET max_seen = greatest(service_watermark.max_seen, excluded.max_seen),
                                last_seen = excluded.last_seen""")
                .param("service", service.code())
                .param("counted", counted)
                .param("epoch", epoch)
                .param("now", Timestamp.from(now))
                .update();
    }

    @Override
    public long floor(Participant service, long epoch) {
        return jdbc.sql("SELECT max_seen FROM service_watermark WHERE service = :service AND floor_epoch = :epoch")
                .param("service", service.code())
                .param("epoch", epoch)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public Set<Participant> seenSince(Instant since) {
        return jdbc
                .sql("SELECT DISTINCT service FROM service_watermark WHERE last_seen >= :since")
                .param("since", Timestamp.from(since))
                .query(String.class)
                .list()
                .stream()
                .flatMap(code -> Participant.of(code).stream())
                .collect(Collectors.toSet());
    }

    @Override
    public Optional<Regression> regression(Participant service, long epoch) {
        return jdbc.sql("""
                        SELECT regression_first_reported, regression_latest_reported, regression_count,
                               regression_logged_at
                        FROM service_watermark
                        WHERE service = :service AND floor_epoch = :epoch AND regression_count > 0""")
                .param("service", service.code())
                .param("epoch", epoch)
                .query((row, n) -> new Regression(
                        row.getLong("regression_first_reported"),
                        row.getLong("regression_latest_reported"),
                        row.getLong("regression_count"),
                        row.getTimestamp("regression_logged_at") == null
                                ? null
                                : row.getTimestamp("regression_logged_at").toInstant()))
                .optional();
    }

    @Override
    public void keepRegression(Participant service, long epoch, long reported, Instant now, boolean logged) {
        int changed = jdbc.sql("""
                        UPDATE service_watermark
                        SET regression_first_reported = coalesce(regression_first_reported, :reported),
                            regression_latest_reported = :reported,
                            regression_count = regression_count + 1,
                            regression_first_at = coalesce(regression_first_at, :now),
                            regression_logged_at = CASE WHEN :logged THEN :now ELSE regression_logged_at END
                        WHERE service = :service AND floor_epoch = :epoch""")
                .param("service", service.code())
                .param("epoch", epoch)
                .param("reported", reported)
                .param("now", Timestamp.from(now))
                .param("logged", logged)
                .update();
        if (changed != 1) {
            // The row is written by observe in the same transaction, so this is a defect, not a state.
            throw new IllegalStateException("No watermark row to keep a regression on");
        }
    }
}
