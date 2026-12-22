package com.ebenyra.transactions.dataaccess.reservation.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.reservation.entities.ReservationRow;
import com.ebenyra.transactions.dataaccess.reservation.mappers.ReservationRowMapper;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The reservation SQL. The conditional move arbitrates competing decisions. */
@Repository
public class JdbcReservations implements Reservations {

    private final JdbcClient jdbc;

    public JdbcReservations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(Scope scope, Reservation reservation, Duration timeToLive) {
        ReservationRow row = ReservationRowMapper.toRow(reservation);
        jdbc.sql("""
                        INSERT INTO reservation (reservation_id, tenant_id, book_id, caller,
                            wallet_id, product, currency, amount_minor, state, expires_at)
                        VALUES (:id, :tenant, :book, :caller, :wallet, :product, :currency,
                            :amount, :state,
                            now() + make_interval(secs => CAST(:ttlMillis AS bigint) / 1000.0))""")
                .param("id", row.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", row.caller())
                .param("wallet", row.walletId())
                .param("product", row.product())
                .param("currency", row.currency())
                .param("amount", row.amountMinor())
                .param("state", row.state())
                .param("ttlMillis", timeToLive == null ? null : timeToLive.toMillis())
                .update();
    }

    @Override
    public Optional<Reservation> find(Scope scope, String caller, UUID id) {
        return jdbc.sql("""
                        SELECT * FROM reservation WHERE reservation_id = :id AND tenant_id = :tenant
                            AND book_id = :book AND caller = :caller""")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .query(JdbcReservations::reservation)
                .optional();
    }

    @Override
    public List<Reservation> ofWallet(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT * FROM reservation WHERE tenant_id = :tenant AND book_id = :book
                            AND wallet_id = :wallet ORDER BY reservation_id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .query(JdbcReservations::reservation)
                .list();
    }

    @Override
    public List<Expired> expired(Product product, int limit) {
        return jdbc.sql("""
                        SELECT * FROM reservation r WHERE state = 'RESERVED' AND product = :product
                            AND expires_at <= now()
                            -- A refused cancellation means another operation holds the decision. Expiry
                            -- cannot win it, and must not crowd out reservations that can still expire.
                            AND NOT EXISTS (SELECT 1 FROM money_operation o
                                WHERE o.reservation_id = r.reservation_id AND o.type = 'CANCEL'
                                    AND o.status = 'REJECTED')
                        ORDER BY expires_at, reservation_id LIMIT :limit""")
                .param("product", product.name())
                .param("limit", limit)
                .query((row, n) -> new Expired(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        reservation(row, n)))
                .list();
    }

    @Override
    public boolean move(UUID id, ReservationTransition transition) {
        return jdbc.sql("""
                                UPDATE reservation SET state = :to, version = version + 1
                                WHERE reservation_id = :id AND state = :from""")
                        .param("to", transition.to().name())
                        .param("id", id)
                        .param("from", transition.from().name())
                        .update()
                == 1;
    }

    private static Reservation reservation(ResultSet row, int rowNumber) throws SQLException {
        return ReservationRowMapper.toDomain(new ReservationRow(
                row.getObject("reservation_id", UUID.class),
                row.getString("caller"),
                row.getObject("wallet_id", UUID.class),
                row.getString("product"),
                row.getString("currency"),
                row.getLong("amount_minor"),
                row.getString("state"),
                row.getLong("version")));
    }
}
