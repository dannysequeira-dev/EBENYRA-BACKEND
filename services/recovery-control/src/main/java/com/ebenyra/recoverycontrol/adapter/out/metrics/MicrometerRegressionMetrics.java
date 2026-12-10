package com.ebenyra.recoverycontrol.adapter.out.metrics;

import com.ebenyra.recoverycontrol.application.port.RegressionMetrics;
import com.ebenyra.recoverycontrol.domain.Participant;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * {@code ebenyra_recovery_watermark_regression_total{participant}} counts the leases refused for a
 * regression, and {@code ebenyra_recovery_watermark_regression_active{participant}} is 1 from the latest refusal
 * until a lease is issued to that service again. The tag is not called {@code service}, because the
 * scrape of the control plane already labels every series {@code service="recovery-control"}.
 *
 * <p>The gauge lives in memory: after a restart of the control plane it is 0 until the service asks
 * again, which it does at every interval and is refused again, because the regression is kept in the
 * database.
 */
@Component
public class MicrometerRegressionMetrics implements RegressionMetrics {

    private final MeterRegistry meters;
    private final Map<Participant, AtomicInteger> flags = new EnumMap<>(Participant.class);

    public MicrometerRegressionMetrics(MeterRegistry meters) {
        this.meters = meters;
        for (Participant participant : Participant.values()) {
            AtomicInteger flag = new AtomicInteger();
            flags.put(participant, flag);
            Gauge.builder("ebenyra.recovery.watermark.regression.active", flag, AtomicInteger::get)
                    .description("1 while the latest lease request of the service was refused for a regression")
                    .tag("participant", participant.code())
                    .register(meters);
            // Registered at 0 so that a series exists before the first regression.
            meters.counter("ebenyra.recovery.watermark.regression", "participant", participant.code());
        }
    }

    @Override
    public void refused(Participant service) {
        flags.get(service).set(1);
        meters.counter("ebenyra.recovery.watermark.regression", "participant", service.code())
                .increment();
    }

    @Override
    public void cleared(Participant service) {
        flags.get(service).set(0);
    }
}
