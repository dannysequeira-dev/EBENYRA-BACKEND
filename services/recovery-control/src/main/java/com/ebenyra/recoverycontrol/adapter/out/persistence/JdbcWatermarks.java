package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.sql.Timestamp;
import java.time.Instant;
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
}
