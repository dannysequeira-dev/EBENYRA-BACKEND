package com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.adapters;

import com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.entities.CounterRow;
import com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.mappers.CounterRowMapper;
import com.ebenyra.archfixtures.modular.compliant.domain.core.entities.Counter;
import com.ebenyra.archfixtures.modular.compliant.domain.core.valueobjects.CounterId;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.dataaccess.CounterRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcCounterRepository implements CounterRepository {

    private final JdbcClient jdbc;
    private final CounterRowMapper mapper = new CounterRowMapper();

    public JdbcCounterRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Counter find(CounterId id) {
        long total = jdbc.sql("SELECT total FROM counter WHERE id = ?")
                .param(id.value())
                .query(Long.class)
                .single();
        return mapper.toDomain(new CounterRow(id.value(), total));
    }

    @Override
    public Stored store(Counter counter) {
        jdbc.sql("UPDATE counter SET total = ? WHERE id = ?")
                .params(counter.total(), counter.id().value())
                .update();
        return new Stored(counter.total());
    }
}
