package dev.crashproof;

import dev.crashproof.support.FakePaymentServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@SpringBootTest
@Import(TestServices.class)
class FakePaymentServerTest {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FakePaymentServer payments;

    @Test
    @Transactional
    void oneChargeSurvivesCallerRollback() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var response = postCharge(payments.chargesUri().resolve(orderId), "50000");
        assertEquals(201, response.statusCode());
        UUID paymentId = UUID.fromString(response.body());

        TestTransaction.flagForRollback();
        TestTransaction.end();

        var charges = jdbc.queryForList(
                "SELECT payment_id, amount_paise FROM charges WHERE order_id = ?", orderId);
        assertEquals(List.of(Map.of("payment_id", paymentId, "amount_paise", 50_000L)), charges);
    }

    @Test
    void requestsWithoutAnIdempotencyKeyGetDistinctPaymentIds() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        URI endpoint = payments.chargesUri().resolve(orderId);
        var first = postCharge(endpoint, "50000");
        var second = postCharge(endpoint, "50000");
        assertEquals(201, first.statusCode());
        assertEquals(201, second.statusCode());
        assertNotEquals(UUID.fromString(first.body()), UUID.fromString(second.body()));
        assertEquals(2, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));
    }

    @Test
    void sameKeyAndPaymentReturnTheOriginalCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        URI endpoint = payments.chargesUri().resolve(orderId);
        String key = UUID.randomUUID().toString();

        var first = postCharge(endpoint, "50000", key);
        var retry = postCharge(endpoint, "50000", key);

        assertEquals(201, first.statusCode());
        assertEquals(201, retry.statusCode());
        UUID paymentId = UUID.fromString(first.body());
        assertEquals(paymentId, UUID.fromString(retry.body()));
        assertEquals(List.of(Map.of("payment_id", paymentId, "idempotency_key", key, "amount_paise", 50_000L)),
                jdbc.queryForList("SELECT payment_id, idempotency_key, amount_paise FROM charges WHERE order_id = ?",
                        orderId));
    }

    @Test
    void reusingKeyForDifferentOrderOrAmountIsRejected() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        String otherId = "ORD-" + UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        URI endpoint = payments.chargesUri().resolve(orderId);
        var first = postCharge(endpoint, "50000", key);
        assertEquals(201, first.statusCode());

        assertEquals(409, postCharge(endpoint, "60000", key).statusCode());
        assertEquals(409, postCharge(payments.chargesUri().resolve(otherId), "50000", key).statusCode());

        assertEquals(List.of(Map.of("payment_id", UUID.fromString(first.body()),
                        "order_id", orderId, "amount_paise", 50_000L)),
                jdbc.queryForList("SELECT payment_id, order_id, amount_paise FROM charges WHERE order_id IN (?, ?)",
                        orderId, otherId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "12.50", "9223372036854775808", "10000000000000000000"})
    void rejectsInvalidAmountWithoutCharging(String amount) throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        assertEquals(400, postCharge(payments.chargesUri().resolve(orderId), amount).statusCode());
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));
    }

    private HttpResponse<String> postCharge(URI endpoint, String amount)
            throws IOException, InterruptedException {
        return postCharge(endpoint, amount, null);
    }

    private HttpResponse<String> postCharge(URI endpoint, String amount, String key)
            throws IOException, InterruptedException {
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofString(amount));
            if (key != null) {
                request.header("Idempotency-Key", key);
            }
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
