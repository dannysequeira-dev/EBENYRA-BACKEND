# EBENYRA — Backend

**Core propietario de sportsbook · Phase 000 (Foundation) · documentación, no implementación.**

EBENYRA se diseña como motor independiente de proveedores para operación propia o distribución comercial B2B. Este repositorio contiene únicamente el backend y sus decisiones de ingeniería; el frontend vive en un repositorio separado. Propietario del proyecto: Danny Sequeira.

## Inicio

1. Leer [CLAUDE.md](CLAUDE.md) y la [constitución](.specify/memory/constitution.md).
2. Consultar el [mapa de arquitectura](docs/architecture/README.md), [catálogo de servicios](services/README.md) y [mapa de dominios](docs/domains/README.md).
3. Revisar [fuentes y precedencia](docs/sources/README.md), [decisiones abiertas](docs/adr/README.md) y [roadmap](docs/roadmap.md).
4. Para Claude Code, seguir [workflow y configuración](docs/engineering/claude-workflow.md). No implementar hasta que el propietario apruebe una especificación y un plan.

## Arquitectura objetivo

35 unidades lógicas de servicio, cada una con su propia base de datos cuando se materialice. No desplegarlas todas de entrada. Core manual-first; feeds, casino y PSP son adaptadores opcionales. Wallet, Transactions, Cashier y Ledger tienen autoridades distintas. Risk y Settlement comparten la misma especificación versionada de payoff.

- P0/P1/P2 describen alcance; F0–F4 describen orden de entrega; Phase 000 es solo preparación documental.
- Grafana, logs, métricas, trazas y reconciliación desde la primera implementación.
- Ningún lenguaje, framework, broker, motor de datos o proveedor cloud se selecciona aquí.
- Solo datos sintéticos y entornos de prueba. No habilitar dinero real sin aprobación legal, operativa, de seguridad y certificación aplicable.

## Estado

No existe código ejecutable, migraciones, infraestructura provisionada ni CI de aplicación. Las carpetas de servicios son fichas de diseño, no microservicios implementados. Los contratos y nombres son semánticos hasta aprobación. No se han verificado resultados de ejecución ni accesos a proveedores.

## Documentación

- [Conocimiento sportsbook](docs/knowledge/README.md)
- [Criterios de ingeniería y entrega](docs/engineering/README.md)
- [Flujos críticos y contratos](docs/architecture/flows-and-contracts.md)
- [Fase de fundación](specs/000-foundation/spec.md)
- [Plantillas](.specify/templates/README.md)
- [Política de seguridad](SECURITY.md)

Repositorio privado; no se concede licencia de redistribución por este README. No almacenar credenciales, datos personales, datos de jugadores ni material propietario de terceros.
