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
    public long observe(Participant service, long watermark, long gateEpoch, Instant now) {
        return jdbc.sql("""
                        INSERT INTO service_watermark (service, max_seen, gate_epoch, last_seen)
                        VALUES (:service, :watermark, :epoch, :now)
                        ON CONFLICT (service) DO UPDATE
                            SET max_seen = greatest(service_watermark.max_seen, excluded.max_seen),
                                gate_epoch = excluded.gate_epoch, last_seen = excluded.last_seen
                        RETURNING max_seen""")
                .param("service", service.code())
                .param("watermark", watermark)
                .param("epoch", gateEpoch)
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    @Override
    public Set<Participant> seenSince(Instant since) {
        return jdbc
                .sql("SELECT service FROM service_watermark WHERE last_seen >= :since")
                .param("since", Timestamp.from(since))
                .query(String.class)
                .list()
                .stream()
                .flatMap(code -> Participant.of(code).stream())
                .collect(Collectors.toSet());
    }
}
