# ADR 0001: Batch reservations in Rust and Redis

- **Status:** Accepted
- **Date:** 2026-11-30

## Context

Orders can contain multiple products and must reserve stock atomically. A
per-product API can partially reserve an order and requires rollback logic in
the core API.

## Decision

Use one batch `POST /reserve` request per order. The inventory engine checks
every stock key in one Lua script, decrements only after all checks pass, and
stores quantities in `hold:{orderId}`. Release and finalize operate at order
scope and are idempotent.

## Consequences

The engine owns reservation atomicity and the core API remains responsible for
order/payment state. Redis must support Lua scripting and TLS in hosted
deployments. Postgres remains the source of truth for catalog stock.
