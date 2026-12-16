package dev.crashproof;

import dev.crashproof.support.CheckoutProcess;
import dev.crashproof.support.CheckoutProcess.Mode;
import dev.crashproof.support.FakePaymentServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SpringBootTest
@Import(TestServices.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCrashTest {
    @Autowired
    PostgreSQLContainer<?> postgres;

    @Autowired
    FakePaymentServer payments;

    @Autowired
    JdbcTemplate jdbc;

    @TempDir
    Path logs;

    private final RecoveryReport report = new RecoveryReport();
    private final Path reportFile = Path.of("target", "crashproof", "index.html");

    @BeforeAll
    void clearPreviousReport() throws IOException {
        Files.deleteIfExists(reportFile);
    }

    @AfterAll
    void publishVerifiedScenarios() throws IOException {
        if (report.isEmpty()) {
            return;
        }
        String html = report.render();
        assertTrue(html.contains("₹500") && !html.contains("{{"), "Incomplete recovery report");
        Files.createDirectories(reportFile.getParent());
        Files.writeString(reportFile, html);
    }

    @Test
    void childCompletesCheckoutNormally() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        runCheckout(orderId, Mode.NORMAL, 0);

        assertEquals(singleChargeId(orderId), paidOrderPaymentId(orderId));
    }

    @Test
    void retryAfterPendingCrashCreatesOnePaidOrderAndOneCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var first = runCheckout(orderId, Mode.CRASH_AFTER_PENDING);
        assertEquals(137, first.exitCode(), first.log());

        String marker = "AFTER_PENDING " + orderId;
        assertTrue(first.log().lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + first.log());
        assertPendingOrder(orderId);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));
        assertEquals(0, payments.chargeRequestsFor(orderId));

        var retry = runCheckout(orderId, Mode.NORMAL);
        assertEquals(0, retry.exitCode(), retry.log());

        UUID paymentId = singleChargeId(orderId);
        assertEquals(paymentId, paidOrderPaymentId(orderId));
        recordRecovery(orderId, paymentId, first, retry);
    }

    @Test
    void crashAfterPaymentLeavesOneChargeAndAPendingOrder() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        verifyPaymentCrash(orderId, runCheckout(orderId, Mode.CRASH_AFTER_PAYMENT));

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
        var first = runCheckout(orderId, Mode.CRASH_AFTER_PAYMENT);
        UUID originalPaymentId = verifyPaymentCrash(orderId, first);

        var retry = runCheckout(orderId, Mode.NORMAL);
        assertEquals(0, retry.exitCode(), retry.log());

        UUID recordedPaymentId = paidOrderPaymentId(orderId);
        assertEquals(originalPaymentId, singleChargeId(orderId));
        assertEquals(originalPaymentId, recordedPaymentId, "The paid order should reference the original charge");
        assertEquals(orderId, jdbc.queryForObject(
                "SELECT idempotency_key FROM charges WHERE order_id = ?", String.class, orderId));
        recordRecovery(orderId, originalPaymentId, first, retry);
    }

    @Test
    void unkeyedRetryAfterPaymentCrashDemonstratesDoubleCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var first = runCheckout(orderId, Mode.UNKEYED_CRASH_AFTER_PAYMENT);
        UUID originalPaymentId = verifyPaymentCrash(orderId, first);

        var retry = runCheckout(orderId, Mode.UNKEYED_RETRY);
        assertEquals(0, retry.exitCode(), retry.log());
        UUID retryPaymentId = paidOrderPaymentId(orderId);
        assertNotEquals(originalPaymentId, retryPaymentId);
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM charges WHERE order_id = ? AND amount_paise = 50000
                  AND idempotency_key IS NULL AND payment_id IN (?, ?)
                """, Integer.class, orderId, originalPaymentId, retryPaymentId));
        var totals = totalsFor(orderId);
        assertEquals(new RecoveryReport.Totals(1, 2, 50_000L, 100_000L, false, 2), totals);
        assertCheckoutResponse(orderId, retryPaymentId, retry);
        report.add(orderId, originalPaymentId, retryPaymentId, totals, first, retry);
        String html = report.render();
        assertTrue(html.contains(orderId) && html.contains(originalPaymentId.toString())
                && html.contains(retryPaymentId.toString()) && html.contains("₹1,000"), "Missing duplicate charge");
    }

    @Test
    void retryAfterPaidCrashReturnsOriginalPaymentId() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var first = runCheckout(orderId, Mode.CRASH_AFTER_PAID);
        assertEquals(137, first.exitCode(), first.log());
        UUID originalPaymentId = singleChargeId(orderId);
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        String marker = "AFTER_PAID " + orderId + " " + originalPaymentId;
        assertTrue(first.log().lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + first.log());

        var retry = runCheckout(orderId, Mode.NORMAL);

        // Check committed state even if the retry failed to return a result.
        assertEquals(originalPaymentId, singleChargeId(orderId));
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        assertEquals(0, retry.exitCode(), retry.log());
        recordRecovery(orderId, originalPaymentId, first, retry);
    }

    private void recordRecovery(String orderId, UUID paymentId, CheckoutResult first, CheckoutResult retry)
            throws IOException {
        assertCheckoutResponse(orderId, paymentId, retry);
        int expectedRequests = first.mode() == Mode.CRASH_AFTER_PAYMENT ? 2 : 1;
        var totals = totalsFor(orderId);
        assertEquals(new RecoveryReport.Totals(1, 1, 50_000L, 50_000L, true, expectedRequests), totals);
        report.add(orderId, paymentId, paymentId, totals, first, retry);
        String html = report.render();
        assertTrue(html.contains(orderId) && html.contains(paymentId.toString()), "Missing run details");
    }

    private void assertCheckoutResponse(String orderId, UUID paymentId, CheckoutResult retry) {
        String success = "CHECKOUT_SUCCESS " + orderId + " " + paymentId;
        assertTrue(retry.log().lines().anyMatch(success::equals), "Expected " + success + "\n" + retry.log());
    }

    private RecoveryReport.Totals totalsFor(String orderId) {
        int requests = payments.chargeRequestsFor(orderId);
        return jdbc.queryForObject("""
                SELECT count(DISTINCT o.order_id), count(c.payment_id), o.amount_paise, sum(c.amount_paise),
                       bool_and(o.payment_id = c.payment_id)
                FROM orders o JOIN charges c USING (order_id) WHERE o.order_id = ?
                GROUP BY o.amount_paise
                """, (row, n) -> new RecoveryReport.Totals(row.getInt(1), row.getInt(2), row.getLong(3),
                        row.getLong(4), row.getBoolean(5), requests), orderId);
    }

    private UUID verifyPaymentCrash(String orderId, CheckoutResult first) {
        String log = first.log();
        assertEquals(137, first.exitCode(), log);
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

    record CheckoutResult(Mode mode, int exitCode, String log, Instant started, Instant stopped) {
        Instant eventTime(String marker) {
            String prefix = marker + " ";
            return log.lines().filter(line -> line.startsWith(prefix))
                    .map(line -> Instant.parse(line.substring(prefix.length())))
                    .findFirst().orElseThrow(() -> new AssertionError("Missing checkout event " + marker));
        }
    }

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

        Instant started = Instant.now();
        Process child = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            if (!child.waitFor(60, TimeUnit.SECONDS)) {
                fail("Checkout timed out. Child output follows.\n" + Files.readString(output));
            }
            Instant stopped = Instant.now();
            return new CheckoutResult(mode, child.exitValue(), Files.readString(output), started, stopped);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
