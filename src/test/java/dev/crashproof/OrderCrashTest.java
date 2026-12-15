package dev.crashproof;

import dev.crashproof.support.CheckoutProcess;
import dev.crashproof.support.CheckoutProcess.Mode;
import dev.crashproof.support.FakePaymentServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SpringBootTest
@Import(TestServices.class)
class OrderCrashTest {
    @Autowired
    PostgreSQLContainer<?> postgres;

    @Autowired
    FakePaymentServer payments;

    @Autowired
    JdbcTemplate jdbc;

    @TempDir
    Path logs;

    @Test
    void childCompletesCheckoutNormally() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        runCheckout(orderId, Mode.NORMAL, 0);

        assertEquals(singleChargeId(orderId), paidOrderPaymentId(orderId));
    }

    @Test
    void retryAfterPendingCrashCreatesOnePaidOrderAndOneCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        String log = runCheckout(orderId, Mode.CRASH_AFTER_PENDING, 137);

        String marker = "AFTER_PENDING " + orderId;
        assertTrue(log.lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + log);
        assertPendingOrder(orderId);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));

        runCheckout(orderId, Mode.NORMAL, 0);

        assertEquals(singleChargeId(orderId), paidOrderPaymentId(orderId));
    }

    @Test
    void crashAfterPaymentLeavesOneChargeAndAPendingOrder() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        crashAfterPayment(orderId);

        // The POST-only endpoint rejects GET without creating a second charge.
        var probe = HttpRequest.newBuilder(payments.chargesUri().resolve(orderId))
                .timeout(Duration.ofSeconds(5)).GET().build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            assertEquals(405, client.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void retryAfterPaymentCrashChargesOrderOnlyOnce() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        UUID originalPaymentId = crashAfterPayment(orderId);

        runCheckout(orderId, Mode.NORMAL, 0);

        UUID recordedPaymentId = paidOrderPaymentId(orderId);
        assertEquals(originalPaymentId, singleChargeId(orderId));
        assertEquals(originalPaymentId, recordedPaymentId, "The paid order should reference the original charge");
    }

    @Test
    void retryAfterPaidCrashReturnsOriginalPaymentId() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        String log = runCheckout(orderId, Mode.CRASH_AFTER_PAID, 137);
        UUID originalPaymentId = singleChargeId(orderId);
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        String marker = "AFTER_PAID " + orderId + " " + originalPaymentId;
        assertTrue(log.lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + log);

        var retry = runCheckout(orderId, Mode.NORMAL);

        // Check committed state even if the retry failed to return a result.
        assertEquals(originalPaymentId, singleChargeId(orderId));
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        assertEquals(0, retry.exitCode(), retry.log());
        String success = "CHECKOUT_SUCCESS " + orderId + " " + originalPaymentId;
        assertTrue(retry.log().lines().anyMatch(success::equals), "Expected " + success + "\n" + retry.log());
    }

    private UUID crashAfterPayment(String orderId) throws IOException, InterruptedException {
        String log = runCheckout(orderId, Mode.CRASH_AFTER_PAYMENT, 137);
        UUID paymentId = singleChargeId(orderId);
        String marker = "AFTER_PAYMENT " + orderId + " " + paymentId;
        assertTrue(log.lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + log);
        assertPendingOrder(orderId);
        return paymentId;
    }

    private void assertPendingOrder(String orderId) {
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM orders
                WHERE order_id = ? AND amount_paise = 50000 AND status = 'PENDING' AND payment_id IS NULL
                """, Integer.class, orderId));
    }

    private UUID paidOrderPaymentId(String orderId) {
        return jdbc.queryForObject("""
                SELECT payment_id FROM orders JOIN charges USING (order_id, payment_id, amount_paise)
                WHERE order_id = ? AND status = 'PAID' AND amount_paise = 50000
                """, UUID.class, orderId);
    }

    private UUID singleChargeId(String orderId) {
        var charges = jdbc.queryForList(
                "SELECT payment_id, amount_paise FROM charges WHERE order_id = ?", orderId);
        assertEquals(1, charges.size(), () -> "Expected one committed charge for " + orderId + ", found " + charges);
        assertEquals(50_000L, charges.getFirst().get("amount_paise"));
        return (UUID) charges.getFirst().get("payment_id");
    }

    private String runCheckout(String orderId, Mode mode, int expectedExit)
            throws IOException, InterruptedException {
        var result = runCheckout(orderId, mode);
        assertEquals(expectedExit, result.exitCode(), result.log());
        return result.log();
    }

    private record CheckoutResult(int exitCode, String log) {}

    private CheckoutResult runCheckout(String orderId, Mode mode) throws IOException, InterruptedException {
        Path output = Files.createTempFile(logs, "checkout-", ".log");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(java, "-cp", classpath, CheckoutProcess.class.getName(),
                orderId, "50000", Integer.toString(payments.chargesUri().getPort()), mode.name());
        var env = builder.environment();
        env.put("CRASHPROOF_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
        env.put("SPRING_DATASOURCE_URL", postgres.getJdbcUrl());
        env.put("SPRING_DATASOURCE_USERNAME", postgres.getUsername());
        env.put("SPRING_DATASOURCE_PASSWORD", postgres.getPassword());

        Process child = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            if (!child.waitFor(60, TimeUnit.SECONDS)) {
                fail("Checkout timed out. Child output follows.\n" + Files.readString(output));
            }
            return new CheckoutResult(child.exitValue(), Files.readString(output));
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
