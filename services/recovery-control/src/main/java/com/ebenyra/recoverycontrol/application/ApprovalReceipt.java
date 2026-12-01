package com.ebenyra.recoverycontrol.application;

/** A kept, pending approval. It reopens nothing by itself, nor do two of them. */
public record ApprovalReceipt(String approvalId, String role, String statementDigest, String state) {}
