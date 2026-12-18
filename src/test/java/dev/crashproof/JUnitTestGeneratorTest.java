package dev.crashproof;

import dev.crashproof.support.CheckoutProcess.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JUnitTestGeneratorTest {
    private static final RecoveryReport.Totals DOUBLE_CHARGE =
            new RecoveryReport.Totals(1, 2, 50_000L, 100_000L, false, 2);

    @Test
    void generatesOneChargeAssertionForTheObservedRetry(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("DoubleChargeReproTest.java");
        JUnitTestGenerator.writeIfDoubleCharged(file, Mode.UNKEYED_CRASH_AFTER_PAYMENT, Mode.UNKEYED_RETRY, DOUBLE_CHARGE);

        String source = Files.readString(file);
        assertTrue(source.contains("class DoubleChargeReproTest extends CheckoutHarness"));
        assertTrue(source.contains("UUID.randomUUID()"));
        assertTrue(source.contains("runCheckout(orderId, Mode.UNKEYED_CRASH_AFTER_PAYMENT)"));
        assertTrue(source.contains("runCheckout(orderId, Mode.UNKEYED_RETRY)"));
        assertTrue(source.contains("assertEquals(1, charges,"));
        assertFalse(source.contains("{{"));
    }

    @Test
    void twoRequestsWithOneChargeProduceNoTest(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("DoubleChargeReproTest.java");
        var oneCharge = new RecoveryReport.Totals(1, 1, 50_000L, 50_000L, true, 2);
        JUnitTestGenerator.writeIfDoubleCharged(file, Mode.UNKEYED_CRASH_AFTER_PAYMENT, Mode.UNKEYED_RETRY, oneCharge);
        assertFalse(Files.exists(file));
    }

    @Test
    void doesNotSubstituteAnUnkeyedReplayForAnotherScenario(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("DoubleChargeReproTest.java");
        JUnitTestGenerator.writeIfDoubleCharged(file, Mode.CRASH_AFTER_PAID, Mode.NORMAL, DOUBLE_CHARGE);
        assertFalse(Files.exists(file));
    }
}
