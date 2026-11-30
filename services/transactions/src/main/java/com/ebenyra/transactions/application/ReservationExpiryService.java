package com.ebenyra.transactions.application;

import com.ebenyra.platform.core.Problem;
import com.ebenyra.transactions.application.port.MoneyMetrics;
import com.ebenyra.transactions.application.port.Reservations;
import com.ebenyra.transactions.domain.Product;
import com.ebenyra.transactions.domain.ReservationExpiry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cancels reservations past their configured time-to-live. Expiry has no effect until the
 * cancellation passes the same commit decision point as a win or a loss, so exactly one of them
 * wins. Only a confirmed, undecided reservation is eligible; a pending or uncertain one never is.
 */
public class ReservationExpiryService {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationExpiryService.class);

    private final Reservations reservations;
    private final MoneyService money;
    private final ReservationExpiry expiry;
    private final MoneyMetrics metrics;

    public ReservationExpiryService(
            Reservations reservations, MoneyService money, ReservationExpiry expiry, MoneyMetrics metrics) {
        this.reservations = reservations;
        this.money = money;
        this.expiry = expiry;
        this.metrics = metrics;
    }

    public void expireDue() {
        // Removing the configuration also stops the expiry of reservations created under it.
        for (Product product : expiry.timeToLive().keySet()) {
            for (Reservations.Expired expired : reservations.expired(product, expiry.batchSize())) {
                try {
                    money.expire(expired.scope(), expired.reservation());
                    metrics.reservationExpired(product);
                } catch (Problem e) {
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
                    metrics.reservationExpiryFailed(product);
                }
            }
        }
    }
}
