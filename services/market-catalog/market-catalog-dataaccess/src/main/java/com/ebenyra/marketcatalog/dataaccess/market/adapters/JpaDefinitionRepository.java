package com.ebenyra.marketcatalog.dataaccess.market.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.dataaccess.market.entities.DefinitionRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.RevisionRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.StoredDocuments;
import com.ebenyra.marketcatalog.dataaccess.market.mappers.StoredMapper;
import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.DefinitionRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;

@Repository
public class JpaDefinitionRepository implements DefinitionRepository {

    private final EntityManager entities;
    private final JdbcClient jdbc;
    private final StoredMapper mapper;

    public JpaDefinitionRepository(EntityManagerFactory factory, JdbcClient jdbc, StoredMapper mapper) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void create(Definition definition, DefinitionRevision first, String actor, String reason) {
        entities.persist(new DefinitionRow(StoredMapper.values(definition)));
        try {
            entities.flush();
        } catch (ConstraintViolationException refused) {
            if ("market_definition_code".equals(refused.getConstraintName())) {
                throw Problem.conflict("CODE_ALREADY_EXISTS", "The code is already used");
            }
            throw refused;
        }
        add(definition.id(), first, actor, reason);
    }

    private void add(UUID id, DefinitionRevision revision, String actor, String reason) {
        entities.persist(new RevisionRow(
                new RevisionRow.Key(id, revision.revision()),
                revision.name(),
                mapper.encode(StoredMapper.content(revision)),
                actor,
                reason,
                Instant.now()));
        entities.flush();
    }

    @Override
    public Optional<Definition> lock(UUID tenantId, UUID id) {
        return read(tenantId, id, LockModeType.PESSIMISTIC_WRITE);
    }

    @Override
    public Optional<Definition> lockShared(UUID tenantId, UUID id) {
        return read(tenantId, id, LockModeType.PESSIMISTIC_READ);
    }

    @Override
    public Optional<Definition> find(UUID tenantId, UUID id) {
        return read(tenantId, id, LockModeType.NONE);
    }

    private Optional<Definition> read(UUID tenantId, UUID id, LockModeType mode) {
        return entities.createQuery(
                        "from MarketDefinitionRow d where d.tenantId = :tenant and d.id = :id", DefinitionRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("id", id)
                .setLockMode(mode)
                .getResultStream()
                .findFirst()
                .map(row -> StoredMapper.definition(row.values()));
    }

    @Override
    public Optional<DefinitionRevision> revision(UUID id, int revision) {
        return Optional.ofNullable(entities.find(RevisionRow.class, new RevisionRow.Key(id, revision)))
                .map(row -> StoredMapper.revision(
                        row.revision(),
                        row.active(),
                        row.name(),
                        mapper.decode(row.document(), StoredDocuments.Content.class)));
    }

    @Override
    public void saveRevision(Definition definition, DefinitionRevision next, String actor, String reason) {
        update(definition);
        add(definition.id(), next, actor, reason);
    }

    @Override
    public void activate(Definition definition, int revision, String actor, String reason) {
        update(definition);
        entities.find(RevisionRow.class, new RevisionRow.Key(definition.id(), revision))
                .activate(actor, reason, Instant.now());
        entities.flush();
    }

    @Override
    public void archive(Definition definition, String actor, String reason) {
        update(definition).archive(actor, reason, Instant.now());
        entities.flush();
    }

    private DefinitionRow update(Definition definition) {
        DefinitionRow row = entities.find(DefinitionRow.class, definition.id());
        row.update(StoredMapper.values(definition));
        entities.flush();
        return row;
    }

    @Override
    public List<Definition> list(UUID tenantId, DefinitionKind kind, UUID after, int limit) {
        var query = entities.createQuery(
                        "from MarketDefinitionRow d where d.tenantId = :tenant and d.kind = :kind"
                                + (after == null ? "" : " and d.id > :after") + " order by d.id",
                        DefinitionRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("kind", kind.name());
        if (after != null) {
            query.setParameter("after", after);
        }
        return query.setMaxResults(limit).getResultList().stream()
                .map(row -> StoredMapper.definition(row.values()))
                .toList();
    }

    /** Plain SQL: the binding of a template lives in the document of its active revision. */
    @Override
    public List<Definition> templates(UUID tenantId, UUID sportId, String periodCode, UUID after, int limit) {
        return jdbc
                .sql("""
                        SELECT d.id FROM market_definition d
                        JOIN market_definition_revision r ON r.entry_id = d.id AND r.revision = d.active_revision
                        WHERE d.tenant_id = :tenant AND d.kind = 'TEMPLATE' AND d.archived_at IS NULL
                            AND r.document -> 'template' ->> 'sportId' = :sport
                            AND (CAST(:period AS text) IS NULL
                                OR jsonb_exists(r.document -> 'template' -> 'periods', :period))
                            AND (CAST(:after AS uuid) IS NULL OR d.id > :after)
                        ORDER BY d.id LIMIT :limit""")
                .param("tenant", tenantId)
                .param("sport", sportId.toString())
                .param("period", periodCode, java.sql.Types.VARCHAR)
                .param("after", after, java.sql.Types.OTHER)
                .param("limit", limit)
                .query(UUID.class)
                .list()
                .stream()
                .map(id -> find(tenantId, id).orElseThrow(Problem::notFound))
                .toList();
    }
}
