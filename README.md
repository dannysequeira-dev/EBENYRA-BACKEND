# EBENYRA Backend

Proprietary sportsbook core for independent operation and commercial distribution. Owner: Danny Sequeira.

**Phase 000 — documentation foundation.** No application code, runtime dependencies, infrastructure, or production operation is authorized. This repository covers backend only.

## Start here

- [Claude Code instructions](CLAUDE.md)
- [Constitution](.specify/memory/constitution.md)
- [Architecture](docs/architecture/README.md)
- [Service catalog](services/README.md)
- [Domain catalog](docs/domains/README.md)
- [Sportsbook knowledge](docs/knowledge/README.md)
- [Engineering standards](docs/engineering/README.md)
- [Roadmap](docs/roadmap.md)
- [Open ADRs](docs/adr/README.md)
- [Source authority](docs/sources/README.md)
- [Phase 000 specification](specs/000-foundation/spec.md)

The target architecture comprises 35 logical services and a private database for every materialized persistent service. Deliver vertical slices rather than deploying every service at once. The core must operate manually without feeds; external feeds, payments, and casino providers are optional adapters. Wallet, Transactions, Cashier, and Ledger have separate authorities. Risk and Settlement share a deterministic, versioned payoff definition. Grafana and operational evidence are required from the first implementation phase.

English is the sole language for repository documentation, specifications, ADRs, agent instructions, comments, identifiers, commit messages, and technical reports. Original external sources can be referenced in translation. Product localization is a separate future capability.

No technology stack has been selected. Service and domain cards are design artifacts, not implementations. This private repository grants no redistribution rights. No real money, credentials, personal data, or third-party proprietary materials may be used without appropriate authorization.
