package dev.crashproof;

import dev.crashproof.support.CheckoutProcess.Mode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class JUnitTestGenerator {
    private JUnitTestGenerator() {}

    static void writeIfDoubleCharged(Path file, Mode crash, Mode retry, RecoveryReport.Totals totals)
            throws IOException {
        if (totals.orders() != 1 || totals.charges() != 2
                || crash != Mode.UNKEYED_CRASH_AFTER_PAYMENT || retry != Mode.UNKEYED_RETRY) {
            return;
        }

        // Only built-in mode names enter the source. Each replay creates its own order.
        try (var input = JUnitTestGenerator.class.getResourceAsStream("/double-charge-test.java.template")) {
            if (input == null) {
                throw new IOException("Missing double-charge-test.java.template");
            }
            String source = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("{{crash}}", crash.name())
                    .replace("{{retry}}", retry.name());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source);
        }
    }
}
