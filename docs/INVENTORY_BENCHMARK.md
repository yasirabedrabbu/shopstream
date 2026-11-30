# Inventory reserve benchmark

The production default is the Rust + Redis engine. This benchmark keeps a
Postgres-only fallback measurable instead of making the choice by assumption.

## Postgres atomic reserve

Run this statement concurrently for the same product:

```sql
UPDATE products
SET stock_quantity = stock_quantity - :quantity,
    updated_at = CURRENT_TIMESTAMP
WHERE id = :product_id
  AND stock_quantity >= :quantity;
```

Treat an update count of `1` as a successful reservation and `0` as sold out.
Wrap the update and a reservation row insert in one transaction.

## Comparison

Run equal workloads against:

1. the SQL statement above;
2. `POST /reserve` on the inventory engine.

Record p50/p95/p99 latency, successful reservations, failed reservations,
negative stock observations, error rate and recovery behavior after a process
restart. Use the same product, stock, quantity and concurrency for both runs.

Do not switch the production architecture based only on latency: the result
must also show zero oversell and correct retry/idempotency behavior.
