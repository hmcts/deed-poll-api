# GOV.UK Pay fixtures

Shaped from GOV.UK Pay's public API reference (docs.payments.service.gov.uk, "Create a payment" and "Get information
about a single payment", read 2026-12-08). Identifiers, references and URLs are invented; nothing here came from a real
account. `created.json` is a `POST /v1/payments` answer (always `created`, unfinished, with `next_url`); `success.json`
is a `GET /v1/payments/{id}` answer for a paid payment, which carries no `next_url`.
