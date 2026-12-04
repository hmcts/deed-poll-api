# Citizen controllers

The `/citizen/**` HTTP surface is reserved for `deed-poll-web`. Anonymous submission and payments belong to a
later plan.

Use the [citizen DTOs](../dto/README.md) for requests and responses. A caseworker sees every field on a case,
including admin-only fields. A citizen sees their own application. `NamespaceSeparationSecurityTest` enforces
the separation between the audiences.

`SecurityConfiguration.citizenFilterChain` admits only a verified `deed_poll_web` S2S token and ignores IDAM
bearer tokens. The first citizen endpoint still needs its own rate limiting and OpenAPI security scheme.
