package com.ebenyra.marketpublication.domain;

import java.util.UUID;

/** The person behind a command, kept beside the workload that sent it. Nothing is authorized by this value. */
public record Attribution(String kind, String reference, UUID decisionId, long grantVersion) {}
