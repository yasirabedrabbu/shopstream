# ShopStream test strategy

## Unit tests

Keep pure validation, totals, token parsing and state-transition tests fast and
isolated. These run on every pull request.

## Core API integration tests

Use Testcontainers with PostgreSQL for:

- `PaymentService.handleEvent`: success, duplicate, amount mismatch and late payment
- `OrderService.create`: all-or-nothing inventory failure and reservation expiry
- `OrderService.cancelMine`: ownership and payment/cancel locking
- `AuthService.refresh`: rotation, concurrent reuse and logout-all

Use a disposable database per test class and apply Flyway migrations before
running assertions. Never use fixed production credentials in these tests.

## Inventory contract tests

Run the Rust engine against a disposable Redis instance and verify:

- a multi-line reserve decrements all lines atomically
- a failing line decrements none
- retrying the same order is idempotent
- release restores every line once
- finalize removes the hold without restoring stock

## Browser smoke test

Add one Playwright test for:

1. sign in as a test customer
2. add the seeded flash-sale product
3. create an order
4. see the reservation countdown
5. complete the configured sandbox payment
6. confirm the order becomes paid

The test must use isolated seeded data and must never run against production.
