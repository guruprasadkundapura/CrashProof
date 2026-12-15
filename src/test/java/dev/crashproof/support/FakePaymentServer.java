package dev.crashproof.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;

public final class FakePaymentServer implements AutoCloseable {
    private static final Pattern CHARGE_PATH = Pattern.compile("/charges/([A-Za-z0-9_-]{1,64})");

    private final HttpServer server;
    private final JdbcTemplate jdbc;
    private final Map<String, Integer> chargeRequests = new ConcurrentHashMap<>();

    public FakePaymentServer(JdbcTemplate jdbc) throws IOException {
        this.jdbc = jdbc;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/charges/", this::charge);
        server.start();
    }

    public URI chargesUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/charges/");
    }

    public int chargeRequestsFor(String orderId) {
        return chargeRequests.getOrDefault(orderId, 0);
    }

    private void charge(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            var path = CHARGE_PATH.matcher(exchange.getRequestURI().getRawPath());
            if (!path.matches()) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String orderId = path.group(1);
            chargeRequests.merge(orderId, 1, Integer::sum);

            // Read one byte beyond the longest positive long to reject oversized bodies.
            String body = new String(exchange.getRequestBody().readNBytes(20), US_ASCII);
            long amountPaise;
            try {
                amountPaise = body.length() > 19 ? 0 : Long.parseLong(body);
            } catch (NumberFormatException invalidAmount) {
                amountPaise = 0;
            }
            if (amountPaise <= 0) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }

            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if (key != null && (key.isBlank() || key.length() > 64)) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }

            // The unique key decides which request creates the charge. Unkeyed requests stay independent.
            var ids = jdbc.queryForList("""
                    INSERT INTO charges (order_id, amount_paise, idempotency_key) VALUES (?, ?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    RETURNING payment_id
                    """, UUID.class, orderId, amountPaise, key);
            if (ids.isEmpty()) {
                ids = jdbc.queryForList("""
                        SELECT payment_id FROM charges
                        WHERE idempotency_key = ? AND order_id = ? AND amount_paise = ?
                        """, UUID.class, key, orderId, amountPaise);
                if (ids.isEmpty()) {
                    exchange.sendResponseHeaders(409, -1);
                    return;
                }
            }

            byte[] response = ids.getFirst().toString().getBytes(US_ASCII);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=us-ascii");
            exchange.sendResponseHeaders(201, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
