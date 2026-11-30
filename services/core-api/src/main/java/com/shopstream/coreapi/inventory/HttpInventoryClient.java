package com.shopstream.coreapi.inventory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** HTTP adapter for the atomic Rust inventory engine. */
@Component
@ConditionalOnProperty(name = "app.inventory.mode", havingValue = "http")
public class HttpInventoryClient implements InventoryClient {

    private final URI baseUri;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Duration timeout;
    private final String internalKey;

    public HttpInventoryClient(
            @Value("${app.inventory.url}") String url,
            @Value("${app.inventory.timeout-ms:3000}") long timeoutMs,
            @Value("${app.inventory.internal-key}") String internalKey,
            ObjectMapper json) {
        String normalized = url.trim().replaceAll("/+$", "");
        this.baseUri = URI.create(normalized);
        this.json = json;
        this.timeout = Duration.ofMillis(timeoutMs);
        if (internalKey.isBlank()) throw new IllegalStateException("INVENTORY_INTERNAL_KEY must be set in HTTP mode");
        this.internalKey = internalKey;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public ReservationResult reserve(UUID orderId, List<Line> lines, Duration hold) {
        try {
            Map<String, Object> body = Map.of(
                    "orderId", orderId,
                    "lines", lines.stream().map(line -> Map.of(
                            "productId", line.productId(),
                            "quantity", line.quantity())).toList());
            HttpResponse<String> response = send("reserve", body, true);
            if (response.statusCode() == 200) {
                return ReservationResult.ok(Instant.now().plus(hold));
            }
            JsonNode error = json.readTree(response.body());
            if (response.statusCode() == 409
                    && "insufficient_stock".equals(error.path("error").asText())) {
                return ReservationResult.soldOut(lines.stream().map(Line::productId).toList());
            }
            throw new IllegalStateException("Inventory reserve failed: HTTP " + response.statusCode());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Inventory request interrupted", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Inventory reserve failed", ex);
        }
    }

    @Override
    public void release(UUID orderId) {
        callIdempotent("release", Map.of("orderId", orderId));
    }

    @Override
    public void finalizeReservation(UUID orderId) {
        callIdempotent("finalize", Map.of("orderId", orderId));
    }

    private void callIdempotent(String endpoint, Map<String, Object> body) {
        try {
            HttpResponse<String> response = send(endpoint, body, true);
            if (response.statusCode() != 200 && response.statusCode() != 404) {
                throw new IllegalStateException("Inventory " + endpoint + " failed: HTTP " + response.statusCode());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Inventory request interrupted", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Inventory " + endpoint + " failed", ex);
        }
    }

    private HttpResponse<String> send(String endpoint, Object body, boolean retry)
            throws Exception {
        String payload = json.writeValueAsString(body);
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve("/" + endpoint))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-Internal-Key", internalKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (retry && response.statusCode() >= 500) {
                return send(endpoint, body, false);
            }
            return response;
        } catch (java.io.IOException ex) {
            if (retry) return send(endpoint, body, false);
            throw ex;
        }
    }
}
