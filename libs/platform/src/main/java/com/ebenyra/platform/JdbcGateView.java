package com.ebenyra.platform;

import com.ebenyra.platform.core.GateView;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the gate of the service and the counter that a restore sets back. It reads only committed
 * state: the caller is outside any transaction.
 */
public final class JdbcGateView implements GateView {

    private final JdbcClient jdbc;

    public JdbcGateView(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public State read() {
        return jdbc.sql("SELECT epoch, phase, nextval('recovery_watermark') AS watermark,"
                        + " (SELECT coalesce(max(epoch), 0) FROM recovery_gate_event) AS event_epoch"
                        + " FROM recovery_gate WHERE singleton")
                .query((row, n) -> new State(
                        row.getLong("epoch"),
                        row.getString("phase"),
                        row.getLong("watermark"),
                        row.getLong("event_epoch")))
                .single();
    }
}
