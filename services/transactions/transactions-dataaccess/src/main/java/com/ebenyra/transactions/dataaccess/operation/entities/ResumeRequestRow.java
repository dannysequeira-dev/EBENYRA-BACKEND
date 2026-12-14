package com.ebenyra.transactions.dataaccess.operation.entities;

import java.util.UUID;

/** The columns of a pending {@code recovery_resume} row that a decision is taken from. */
public record ResumeRequestRow(UUID id, String requestedBy) {}
