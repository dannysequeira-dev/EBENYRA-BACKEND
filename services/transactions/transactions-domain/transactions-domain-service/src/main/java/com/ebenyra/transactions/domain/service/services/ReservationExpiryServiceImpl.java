package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationExpiry;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.input.service.MoneyService;
import com.ebenyra.transactions.domain.service.ports.input.service.ReservationExpiryService;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cancels reservations past their configured time-to-live. Expiry has no effect until the
 * cancellation passes the same commit decision point as a win or a loss, so exactly one of them
 * wins. Only a confirmed, undecided reservation is eligible; a pending or uncertain one never is.
 */
public class ReservationExpiryServiceImpl implements ReservationExpiryService {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationExpiryServiceImpl.class);

    private final Reservations reservations;
    private final MoneyService money;
    private final ReservationExpiry expiry;
    private final MoneyMetrics metrics;
    private final UnitOfWork transaction;

    public ReservationExpiryServiceImpl(
            Reservations reservations,
            MoneyService money,
            ReservationExpiry expiry,
            MoneyMetrics metrics,
            UnitOfWork transaction) {
        this.reservations = reservations;
        this.money = money;
        this.expiry = expiry;
        this.metrics = metrics;
        this.transaction = transaction;
    }

    @Override
    public void expireDue() {
        try {
            transaction.admittedRun(AdmissionMode.REGULAR, () -> {});
        } catch (Problem fenced) {
            LOG.debug("Expiry waits: {}", fenced.code());
            return;
        }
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
