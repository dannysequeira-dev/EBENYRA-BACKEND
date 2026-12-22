package com.ebenyra.transactions.dataaccess.operation.entities;

/** The columns of a denied {@code intent_decision} row that state its verdict. */
public record IntentDenialRow(String payloadHash, int httpStatus, String code, String message) {}
