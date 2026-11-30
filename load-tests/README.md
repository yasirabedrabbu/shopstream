# Inventory load test

This scenario sends 100 concurrent one-unit orders for the same product. Seed
the product with stock `10`, provide 100 valid customer access tokens, and run:

```bash
k6 run -e API_URL=http://localhost:8080/api/v1 \
  -e PRODUCT_ID=<product-uuid> \
  -e TOKENS="token1,token2,...,token100" \
  load-tests/inventory-oversell.js
```

The API must use `INVENTORY_MODE=http`, not the stub. Verify afterward that
exactly 10 reservations/orders are successful and Redis stock never becomes
negative. The script checks contention responses; final paid/finalized counts
should be verified through the admin order report after payment simulation.
