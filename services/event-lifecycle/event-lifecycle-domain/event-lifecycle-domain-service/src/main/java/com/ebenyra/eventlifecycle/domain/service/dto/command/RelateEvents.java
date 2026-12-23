package com.ebenyra.eventlifecycle.domain.service.dto.command;

import java.util.UUID;

public record RelateEvents(
        String type, UUID sourceId, Integer expectedSourceRevision, UUID targetId, Integer expectedTargetRevision) {}
