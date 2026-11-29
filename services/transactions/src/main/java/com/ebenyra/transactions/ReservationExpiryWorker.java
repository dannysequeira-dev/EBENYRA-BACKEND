package com.ebenyra.transactions;

import com.ebenyra.platform.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cancels reservations past their configured time-to-live. Expiry has no effect until the
 * cancellation passes the same commit decision point as a win or a loss, so exactly one of them
 * wins. Only a confirmed, undecided reservation is eligible; a pending or uncertain one never is.
 */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
public class ReservationExpiryWorker {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationExpiryWorker.class);

    private final OperationStore store;
    private final MoneyService money;
    private final ReservationProperties reservations;
    private final MeterRegistry meters;

    public ReservationExpiryWorker(
            OperationStore store, MoneyService money, ReservationProperties reservations, MeterRegistry meters) {
        this.store = store;
        this.money = money;
        this.reservations = reservations;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery.interval}")
    public void run() {
        // Removing the configuration also stops the expiry of reservations created under it.
        for (Product product : reservations.expiry().keySet()) {
            for (OperationStore.Expired expired : store.expiredReservations(product, reservations.expiryBatchSize())) {
                try {
                    money.expire(expired.scope(), expired.reservation());
                    meters.counter("ebenyra.reservations.expired", "product", product.name())
                            .increment();
                } catch (ApiException e) {
                    // A competing decision of the owner committed first.
                    LOG.info(
                            "Reservation {} was not expired: {}",
                            expired.reservation().id(),
                            e.code());
                } catch (RuntimeException e) {
                    // One failing reservation must not stall the others; it is retried next cycle.
                    LOG.error(
                            "Expiry of reservation {} failed",
                            expired.reservation().id(),
                            e);
                    meters.counter("ebenyra.reservations.expiry.failures", "product", product.name())
                            .increment();
                }
            }
        }
    }
}
