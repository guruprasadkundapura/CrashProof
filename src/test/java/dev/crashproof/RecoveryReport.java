package dev.crashproof;

import dev.crashproof.CheckoutHarness.CheckoutResult;
import dev.crashproof.support.CheckoutProcess.Mode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Locale;
import java.util.UUID;

/** One test class invocation, including only verified retries. Never embed child JVM logs. */
final class RecoveryReport {
    private static final DateTimeFormatter RUN_TIME = DateTimeFormatter
            .ofPattern("dd MMM uuuu · HH:mm:ss 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private final EnumMap<Mode, String> scenarios = new EnumMap<>(Mode.class);

    record Totals(int orders, int charges, long orderPaise, long chargedPaise, boolean idMatches, int requests) {}

    boolean isEmpty() {
        return scenarios.isEmpty();
    }

    void add(String orderId, UUID paymentId, UUID retryPaymentId, Totals totals,
             CheckoutResult first, CheckoutResult retry) {
        Instant start = first.started();
        String pending = "PENDING " + orderId;
        String payment = "PAYMENT " + paymentId;
        CheckoutResult charged = first.mode() == Mode.CRASH_AFTER_PENDING ? retry : first;
        CheckoutResult paid = first.mode() == Mode.CRASH_AFTER_PAID ? first : retry;
        Instant recovered = switch (first.mode()) {
            case CRASH_AFTER_PENDING -> retry.eventTime(pending);
            case CRASH_AFTER_PAYMENT, UNKEYED_CRASH_AFTER_PAYMENT -> retry.eventTime("PAYMENT " + retryPaymentId);
            case CRASH_AFTER_PAID -> retry.eventTime("RETURNED " + paymentId);
            default -> throw new IllegalArgumentException("Expected a crash scenario");
        };
        var rupees = NumberFormat.getNumberInstance(Locale.ENGLISH);
        String amount = rupees.format(BigDecimal.valueOf(totals.chargedPaise(), 2));
        String unit = rupees.format(BigDecimal.valueOf(totals.orderPaise(), 2));
        scenarios.put(first.mode(), """
                data-run="%s" data-duration="%s" data-order="%s" data-payment="%s"
                data-retry-payment="%s" data-unit="₹%s"
                data-orders="%d" data-charges="%d" data-amount="₹%s" data-match="%b" data-requests="%d" data-exit="%d"
                data-created="%s" data-charged="%s" data-crash="%s" data-restart="%s"
                data-recovered="%s" data-completed="%s"
                """.formatted(RUN_TIME.format(start), elapsed(start, retry.stopped()), orderId, paymentId,
                retryPaymentId, unit,
                totals.orders(), totals.charges(), amount, totals.idMatches(), totals.requests(), first.exitCode(),
                elapsed(start, first.eventTime(pending)), elapsed(start, charged.eventTime(payment)),
                elapsed(start, first.stopped()), elapsed(start, retry.started()),
                elapsed(start, recovered), elapsed(start, paid.eventTime("PAID " + retryPaymentId))));
    }

    String render() throws IOException {
        try (var input = RecoveryReport.class.getResourceAsStream("/recovery-report.html")) {
            if (input == null) {
                throw new IOException("Missing recovery-report.html template");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("{{pending}}", scenarios.getOrDefault(Mode.CRASH_AFTER_PENDING, "hidden"))
                    .replace("{{payment}}", scenarios.getOrDefault(Mode.CRASH_AFTER_PAYMENT, "hidden"))
                    .replace("{{broken}}", scenarios.getOrDefault(Mode.UNKEYED_CRASH_AFTER_PAYMENT, "hidden"))
                    .replace("{{paid}}", scenarios.getOrDefault(Mode.CRASH_AFTER_PAID, "hidden"));
        }
    }

    private static String elapsed(Instant start, Instant event) {
        return String.format(Locale.ROOT, "%.3fs", Duration.between(start, event).toMillis() / 1000.0);
    }
}
