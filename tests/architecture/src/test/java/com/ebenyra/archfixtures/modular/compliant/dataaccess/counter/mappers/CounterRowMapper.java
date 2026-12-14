package com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.mappers;

import com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.entities.CounterRow;
import com.ebenyra.archfixtures.modular.compliant.domain.core.entities.Counter;
import com.ebenyra.archfixtures.modular.compliant.domain.core.valueobjects.CounterId;

public final class CounterRowMapper {

    public Counter toDomain(CounterRow row) {
        return new Counter(new CounterId(row.id()), row.total());
    }
}
