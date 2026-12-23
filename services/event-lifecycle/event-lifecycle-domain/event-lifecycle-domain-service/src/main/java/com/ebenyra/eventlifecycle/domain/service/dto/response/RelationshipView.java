package com.ebenyra.eventlifecycle.domain.service.dto.response;

import java.util.UUID;

public record RelationshipView(UUID id, String type, UUID sourceId, UUID targetId) {}
