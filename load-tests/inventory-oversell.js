import http from "k6/http";
import { check } from "k6";
import { Counter } from "k6/metrics";

// Run with:
// k6 run -e API_URL=http://localhost:8080/api/v1 \
//   -e PRODUCT_ID=<uuid> -e TOKENS="jwt1,jwt2,..." load-tests/inventory-oversell.js
export const options = {
  scenarios: {
    buyers: { executor: "constant-vus", vus: 100, duration: "15s" },
  },
  thresholds: {
    http_req_failed: ["rate<0.02"],
    reservation_conflicts: ["count>=90"],
  },
};

export const reservationConflicts = new Counter("reservation_conflicts");

const address = {
  fullName: "Load Test Buyer",
  phone: "01700000000",
  line1: "1 Test Road",
  line2: null,
  city: "Dhaka",
  state: null,
  postalCode: "1200",
  country: "BD",
};

export default function () {
  const tokens = (__ENV.TOKENS || "").split(",").filter(Boolean);
  const token = tokens[(__VU - 1) % Math.max(tokens.length, 1)];
  const response = http.post(
    `${__ENV.API_URL || "http://localhost:8080/api/v1"}/orders`,
    JSON.stringify({
      items: [{ productId: __ENV.PRODUCT_ID, quantity: 1 }],
      shippingAddress: address,
    }),
    { headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` } },
  );
  check(response, {
    "order request is accepted or sold out": (res) => res.status === 201 || res.status === 409,
  });
  if (response.status === 409) reservationConflicts.add(1);
}
