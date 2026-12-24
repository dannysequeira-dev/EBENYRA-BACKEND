package com.ebenyra.marketcatalog.dataaccess.market.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.dataaccess.market.entities.MarketRevisionRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.MarketRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.SelectionRow;
import com.ebenyra.marketcatalog.dataaccess.market.mappers.StoredMapper;
import com.ebenyra.marketcatalog.domain.core.entities.Market;
import com.ebenyra.marketcatalog.domain.core.entities.MarketChange;
import com.ebenyra.marketcatalog.domain.core.valueobjects.MarketState;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;

@Repository
public class JpaMarketRepository implements MarketRepository {

    private final EntityManager entities;
    private final StoredMapper mapper;

    public JpaMarketRepository(EntityManagerFactory factory, StoredMapper mapper) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.mapper = mapper;
    }

    @Override
    public void create(Market market, String actor, String reason) {
        entities.persist(new MarketRow(mapper.values(market), actor, reason));
        try {
            entities.flush();
        } catch (ConstraintViolationException refused) {
            if ("market_identity".equals(refused.getConstraintName())) {
                throw Problem.conflict("MARKET_ALREADY_EXISTS", "The market already exists");
            }
            throw refused;
        }
        add(market, 0);
        record(market, actor, reason);
        // A market made DEFINED at once: its selections are stored before the database closes them.
        entities.flush();
    }

    private void record(Market market, String actor, String reason) {
        entities.persist(new MarketRevisionRow(
                new MarketRevisionRow.Key(market.id(), market.revision()),
                market.state().name(),
                actor,
                reason,
                Instant.now(),
                market.selections().size()));
    }

    @Override
    public List<MarketChange> history(UUID marketId, int after, int limit) {
        return entities
                .createQuery(
                        "from MarketChangeRow c where c.key.marketId = :market and c.key.revision > :after"
                                + " order by c.key.revision",
                        MarketRevisionRow.class)
                .setParameter("market", marketId)
                .setParameter("after", after)
                .setMaxResults(limit)
                .getResultList()
                .stream()
                .map(row -> new MarketChange(
                        row.revision(),
                        MarketState.valueOf(row.state()),
                        row.actor(),
                        row.reason(),
                        row.recordedAt(),
                        row.selections()))
                .toList();
    }

    private void add(Market market, int stored) {
        List<SelectionOption> selections = market.selections();
        for (int i = stored; i < selections.size(); i++) {
            SelectionOption option = selections.get(i);
            entities.persist(new SelectionRow(
                    new SelectionRow.Key(market.id(), option.key()), option.outcome(), option.participantId(), i));
        }
    }

    @Override
    public Optional<Market> findByKey(
            UUID tenantId, UUID eventId, UUID typeId, String periodCode, String specifierKey) {
        return query(
                        "m.eventId = :event and m.typeId = :type and m.periodCode = :period"
                                + " and m.specifierKey = :key",
                        tenantId)
                .setParameter("event", eventId)
                .setParameter("type", typeId)
                .setParameter("period", periodCode)
                .setParameter("key", specifierKey)
                .getResultStream()
                .findFirst()
                .map(this::market);
    }

    @Override
    public Optional<Market> lock(UUID tenantId, UUID id) {
        return query("m.id = :id", tenantId)
                .setParameter("id", id)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream()
                .findFirst()
                .map(this::market);
    }

    @Override
    public Optional<Market> find(UUID tenantId, UUID id) {
        return query("m.id = :id", tenantId)
                .setParameter("id", id)
                .getResultStream()
                .findFirst()
                .map(this::market);
    }

    @Override
    public void save(Market market, String actor, String reason) {
        MarketRow row = entities.find(MarketRow.class, market.id());
        int stored = selections(market.id()).size();
        // Selections are added while the row still says DRAFT.
        add(market, stored);
        entities.flush();
        row.change(market.state().name(), market.revision(), actor, reason);
        record(market, actor, reason);
        entities.flush();
    }

    @Override
    public List<Market> byEvent(UUID tenantId, UUID eventId, UUID after, int limit) {
        TypedQuery<MarketRow> query = query(
                        "m.eventId = :event" + (after == null ? "" : " and m.id > :after"), tenantId)
                .setParameter("event", eventId);
        if (after != null) {
            query.setParameter("after", after);
        }
        List<MarketRow> page = query.setMaxResults(limit).getResultList();
        if (page.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<SelectionRow>> selections = entities.createQuery(
                        "from MarketSelectionRow s where s.key.marketId in :markets order by s.ordinal",
                        SelectionRow.class)
                .setParameter(
                        "markets", page.stream().map(row -> row.values().id()).toList())
                .getResultStream()
                .collect(Collectors.groupingBy(SelectionRow::marketId));
        return page.stream()
                .map(row -> market(row, selections.getOrDefault(row.values().id(), List.of())))
                .toList();
    }

    private TypedQuery<MarketRow> query(String condition, UUID tenantId) {
        return entities.createQuery(
                        "from MarketRow m where m.tenantId = :tenant and " + condition + " order by m.id",
                        MarketRow.class)
                .setParameter("tenant", tenantId);
    }

    private List<SelectionRow> selections(UUID marketId) {
        return entities.createQuery(
                        "from MarketSelectionRow s where s.key.marketId = :market order by s.ordinal",
                        SelectionRow.class)
                .setParameter("market", marketId)
                .getResultList();
    }

    private Market market(MarketRow row) {
        return market(row, selections(row.values().id()));
    }

    private Market market(MarketRow row, List<SelectionRow> selections) {
        return mapper.market(
                row.values(),
                selections.stream()
                        .map(selection -> new SelectionOption(selection.outcome(), selection.participantId()))
                        .toList());
    }
}
