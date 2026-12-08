# ADR-023 — Watermark regression and an independent trust anchor

- Status: **proposed; part 1 (same-epoch regression) is implemented, the trust anchor is not approved.** The first part
  is implemented under ADR-019 M5; the second needs approval. This status is a decision pending owner confirmation.
- Date: 2026-12-07
- Owner: Danny Sequeira

## What can be detected now (no new infrastructure)

- **A database restored from an older epoch**: refused by admission and by the gate trigger (ADR-020).
- **A same-epoch restore of a service database**: visible when the watermark that the service reports is below the
  floor that the control plane signed for that epoch. The watermark advances on every lease request, so a restore is
  missed if the dump was taken within about one lease interval before the incident. The service fences itself,
  the control plane records a `WATERMARK_REGRESSION` log entry and exports a metric, and an alert fires. No incident is
  started automatically.

## What cannot be detected locally

A restore of the control plane's own database, and a restore of every database together with a configuration
rollback, leave no local evidence of an earlier state, because the memory that would show it was restored too.
Detecting these requires an independent durable trust anchor outside the restored hosts, for example control-head
digests sent to write-once storage off the host. No vendor is proposed. The owner must decide the anchor before any
claim of arbitrary rollback detection is made. This ADR makes no such claim.

## Approval

Pending for the anchor.
