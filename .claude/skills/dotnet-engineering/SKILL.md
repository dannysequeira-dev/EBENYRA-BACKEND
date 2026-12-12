---
name: dotnet-engineering
description: Evaluate or maintain explicitly approved C#/.NET code.
---

# dotnet-engineering

Alternative, not parallel default. Supported .NET LTS, nullable types, cancellation, decimal/checked money. Pin SDK/locks; dotnet format --verify-no-changes, build -warnaserror, test and dependency audit.

ADR-013 does not currently adopt this runtime. If a Rich DDD .NET service is separately approved, apply ADR-026 with separate projects, interfaces, constructor injection, a host project and enforced project-reference architecture tests.
