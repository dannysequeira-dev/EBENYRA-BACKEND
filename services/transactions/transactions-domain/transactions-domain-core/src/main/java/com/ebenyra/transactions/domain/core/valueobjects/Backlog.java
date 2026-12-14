package com.ebenyra.transactions.domain.core.valueobjects;

/** The unfinished work, as monitoring sees it. */
public record Backlog(long pending, long blocked, long oldestPendingSeconds) {}
