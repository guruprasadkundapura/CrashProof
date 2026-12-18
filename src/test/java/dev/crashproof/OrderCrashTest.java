package dev.crashproof;

import dev.crashproof.support.CheckoutProcess.Mode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCrashTest extends CheckoutHarness {
    private final RecoveryReport report = new RecoveryReport();
    private final Path reportFile = Path.of("target", "crashproof", "index.html");
    private final Path reproducerFile = reportFile.resolveSibling("DoubleChargeReproTest.java");

    @BeforeAll
    void clearPreviousOutputs() throws IOException {
        Files.deleteIfExists(reportFile);
        Files.deleteIfExists(reproducerFile);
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
        var checkout = runCheckout(orderId, Mode.NORMAL);

        assertEquals(0, checkout.exitCode(), checkout.log());
        assertEquals(singleChargeId(orderId), paidOrderPaymentId(orderId));
    }

    @Test
    void retryAfterPendingCrashCreatesOnePaidOrderAndOneCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var first = runCheckout(orderId, Mode.CRASH_AFTER_PENDING);
        verifyPendingCrash(orderId, first);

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
        recordVerifiedRetry(orderId, originalPaymentId, retryPaymentId, totals, first, retry);
    }

    @Test
    void retryAfterPaidCrashReturnsOriginalPaymentId() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        var first = runCheckout(orderId, Mode.CRASH_AFTER_PAID);
        UUID originalPaymentId = verifyPaidCrash(orderId, first);

        var retry = runCheckout(orderId, Mode.NORMAL);

        // Check committed state even if the retry failed to return a result.
        assertEquals(originalPaymentId, singleChargeId(orderId));
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        assertEquals(0, retry.exitCode(), retry.log());
        recordRecovery(orderId, originalPaymentId, first, retry);
    }

    private void recordRecovery(String orderId, UUID paymentId, CheckoutResult first, CheckoutResult retry)
            throws IOException {
        int expectedRequests = first.mode() == Mode.CRASH_AFTER_PAYMENT ? 2 : 1;
        var totals = totalsFor(orderId);
        assertEquals(new RecoveryReport.Totals(1, 1, 50_000L, 50_000L, true, expectedRequests), totals);
        recordVerifiedRetry(orderId, paymentId, paymentId, totals, first, retry);
    }

    private void recordVerifiedRetry(String orderId, UUID paymentId, UUID retryPaymentId,
                                     RecoveryReport.Totals totals, CheckoutResult first, CheckoutResult retry)
            throws IOException {
        assertCheckoutResponse(orderId, retryPaymentId, retry);
        report.add(orderId, paymentId, retryPaymentId, totals, first, retry);
        String html = report.render();
        assertTrue(html.contains(orderId) && html.contains(paymentId.toString()), "Missing run details");
        if (totals.charges() == 2) {
            assertTrue(html.contains(retryPaymentId.toString()) && html.contains("₹1,000"), "Missing duplicate charge");
        }
        JUnitTestGenerator.writeIfDoubleCharged(reproducerFile, first.mode(), retry.mode(), totals);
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
}
