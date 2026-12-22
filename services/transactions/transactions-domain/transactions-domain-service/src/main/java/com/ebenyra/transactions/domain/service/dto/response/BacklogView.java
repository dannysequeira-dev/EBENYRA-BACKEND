package com.ebenyra.transactions.domain.service.dto.response;

/** The unfinished work, as monitoring sees it. */
public record BacklogView(long pending, long blocked, long oldestPendingSeconds) {}
