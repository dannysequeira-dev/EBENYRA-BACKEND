package com.ebenyra.marketcatalog.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

public record Page<T>(List<T> items, UUID next) {
    public Page {
        items = List.copyOf(items);
    }
}
