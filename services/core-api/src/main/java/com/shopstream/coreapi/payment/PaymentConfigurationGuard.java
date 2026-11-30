package com.shopstream.coreapi.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * Mock payments are intentionally available for local development only.
 * Starting with this unsafe combination must fail rather than silently
 * exposing a customer-controlled "paid" endpoint.
 */
@Component
public class PaymentConfigurationGuard {

    private final boolean mockEnabled;
    private final boolean sslcommerzEnabled;
    private final boolean sslcommerzSandbox;
    private final Environment environment;

    public PaymentConfigurationGuard(
            @Value("${app.payment.mock-enabled:false}") boolean mockEnabled,
            @Value("${app.payment.sslcommerz.enabled:false}") boolean sslcommerzEnabled,
            @Value("${app.payment.sslcommerz.sandbox:true}") boolean sslcommerzSandbox,
            Environment environment) {
        this.mockEnabled = mockEnabled;
        this.sslcommerzEnabled = sslcommerzEnabled;
        this.sslcommerzSandbox = sslcommerzSandbox;
        this.environment = environment;
    }

    @PostConstruct
    void validate() {
        boolean production = environment.matchesProfiles("prod", "production");
        boolean liveSslcommerz = sslcommerzEnabled && !sslcommerzSandbox;
        if (mockEnabled && (production || liveSslcommerz)) {
            throw new IllegalStateException(
                    "PAYMENT_MOCK_ENABLED must be false in production or with live SSLCOMMERZ");
        }
    }
}
