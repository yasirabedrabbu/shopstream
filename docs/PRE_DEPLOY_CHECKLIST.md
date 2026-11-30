# ShopStream pre-deploy checklist

## Security configuration

- [ ] `PAYMENT_MOCK_ENABLED=false`
- [ ] `SEED_ENABLED=false`
- [ ] `SEED_TEST_ACCOUNTS=false`
- [ ] `SWAGGER_ENABLED=false`
- [ ] `JWT_ISSUER` is identical in core-api and inventory-engine
- [ ] Production secrets are configured outside git
- [ ] CORS contains only the production web origin

## Inventory and payments

- [ ] `INVENTORY_MODE=http` is enabled; `stub` is never used in production
- [ ] Inventory engine is reachable only by core-api
- [ ] Redis uses `rediss://` and TLS connectivity has been tested
- [ ] Stock is seeded from Postgres and reconciliation has been run
- [ ] SSLCOMMERZ sandbox is disabled only after a successful live configuration check
- [ ] Refund flow has been verified with a sandbox transaction

## Operations

- [ ] Database migrations complete successfully
- [ ] Java and web CI workflows are green
- [ ] Rust build passes on the deployment target
- [ ] Neon, Redis, web host and Java host quotas/cold starts are reviewed
- [ ] Scheduled jobs have a single-instance/distributed-lock strategy
- [ ] SSE connection, command-rate and reconnect limits are verified
- [ ] The inventory oversell load test passes repeatedly with stock 10
