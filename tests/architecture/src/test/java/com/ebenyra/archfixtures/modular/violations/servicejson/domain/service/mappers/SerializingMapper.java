package com.ebenyra.archfixtures.modular.violations.servicejson.domain.service.mappers;

import tools.jackson.databind.json.JsonMapper;

public final class SerializingMapper {

    public String write(JsonMapper mapper, Object value) {
        return mapper.writeValueAsString(value);
    }
}
