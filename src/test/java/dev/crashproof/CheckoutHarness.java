package dev.crashproof;

import dev.crashproof.support.CheckoutProcess;
import dev.crashproof.support.CheckoutProcess.Mode;
import dev.crashproof.support.FakePaymentServer;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Keeps PostgreSQL and fake payments alive across disposable checkout JVMs. */
@SpringBootTest
@Import(TestServices.class)
abstract class CheckoutHarness {
    @Autowired
    PostgreSQLContainer<?> postgres;

    @Autowired
    FakePaymentServer payments;

    @Autowired
    JdbcTemplate jdbc;

    @TempDir
    Path logs;

    void verifyPendingCrash(String orderId, CheckoutResult first) {
        assertEquals(137, first.exitCode(), first.log());

        String marker = "AFTER_PENDING " + orderId;
        assertTrue(first.log().lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + first.log());
        assertPendingOrder(orderId);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));
        assertEquals(0, payments.chargeRequestsFor(orderId));
    }

    UUID verifyPaymentCrash(String orderId, CheckoutResult first) {
        String log = first.log();
        assertEquals(137, first.exitCode(), log);
        UUID paymentId = singleChargeId(orderId);
        String marker = "AFTER_PAYMENT " + orderId + " " + paymentId;
        assertTrue(log.lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + log);
        assertPendingOrder(orderId);
        return paymentId;
    }

    UUID verifyPaidCrash(String orderId, CheckoutResult first) {
        assertEquals(137, first.exitCode(), first.log());
        UUID originalPaymentId = singleChargeId(orderId);
        assertEquals(originalPaymentId, paidOrderPaymentId(orderId));
        String marker = "AFTER_PAID " + orderId + " " + originalPaymentId;
        assertTrue(first.log().lines().anyMatch(marker::equals), "Missing crash point in child output.\n" + first.log());
        return originalPaymentId;
    }

    void assertCheckoutResponse(String orderId, UUID paymentId, CheckoutResult retry) {
        String success = "CHECKOUT_SUCCESS " + orderId + " " + paymentId;
        assertTrue(retry.log().lines().anyMatch(success::equals), "Expected " + success + "\n" + retry.log());
    }

    private void assertPendingOrder(String orderId) {
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM orders
                WHERE order_id = ? AND amount_paise = 50000 AND status = 'PENDING' AND payment_id IS NULL
                """, Integer.class, orderId));
    }

    UUID paidOrderPaymentId(String orderId) {
        return jdbc.queryForObject("""
                SELECT payment_id FROM orders JOIN charges USING (order_id, payment_id, amount_paise)
                WHERE order_id = ? AND status = 'PAID' AND amount_paise = 50000
                """, UUID.class, orderId);
    }

    UUID singleChargeId(String orderId) {
        var charges = jdbc.queryForList(
                "SELECT payment_id, amount_paise FROM charges WHERE order_id = ?", orderId);
        assertEquals(1, charges.size(), () -> "Expected one committed charge for " + orderId + ", found " + charges);
        assertEquals(50_000L, charges.getFirst().get("amount_paise"));
        return (UUID) charges.getFirst().get("payment_id");
    }

    record CheckoutResult(Mode mode, int exitCode, String log, Instant started, Instant stopped) {
        Instant eventTime(String marker) {
            String prefix = marker + " ";
            return log.lines().filter(line -> line.startsWith(prefix))
                    .map(line -> Instant.parse(line.substring(prefix.length())))
                    .findFirst().orElseThrow(() -> new AssertionError("Missing checkout event " + marker));
        }
    }

    CheckoutResult runCheckout(String orderId, Mode mode) throws IOException, InterruptedException {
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
