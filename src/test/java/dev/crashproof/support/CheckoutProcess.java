package dev.crashproof.support;

import dev.crashproof.CrashProofApplication;
import dev.crashproof.order.OrderService;
import org.springframework.boot.SpringApplication;

import java.time.Instant;
import java.util.List;

public final class CheckoutProcess {
    public enum Mode {
        NORMAL, CRASH_AFTER_PENDING, CRASH_AFTER_PAYMENT, CRASH_AFTER_PAID,
        UNKEYED_CRASH_AFTER_PAYMENT, UNKEYED_RETRY
    }

    public static void main(String[] args) throws Exception {
        long parentPid = ProcessHandle.current().parent().orElseThrow().pid();
        if (!Long.toString(parentPid).equals(System.getenv("CRASHPROOF_PARENT_PID"))) {
            throw new IllegalStateException("Checkout must be launched by the test process");
        }

        String orderId = args[0];
        long amountPaise = Long.parseLong(args[1]);
        Mode mode = Mode.valueOf(args[3]);
        var application = new SpringApplication(CrashProofApplication.class);
        if (mode == Mode.UNKEYED_CRASH_AFTER_PAYMENT || mode == Mode.UNKEYED_RETRY) {
            application.addPrimarySources(List.of(UnkeyedPaymentClient.class));
        }
        try (var context = application.run(
                "--spring.profiles.active=checkout-child",
                "--spring.sql.init.mode=never",
                "--crashproof.fake-payment-port=" + args[2])) {
            var result = context.getBean(OrderService.class).checkout(orderId, amountPaise, () -> {
                System.out.println("PENDING " + orderId + " " + Instant.now());
                if (mode == Mode.CRASH_AFTER_PENDING) {
                    halt("AFTER_PENDING " + orderId);
                }
            }, paymentId -> {
                System.out.println("PAYMENT " + paymentId + " " + Instant.now());
                if (mode == Mode.CRASH_AFTER_PAYMENT || mode == Mode.UNKEYED_CRASH_AFTER_PAYMENT) {
                    halt("AFTER_PAYMENT " + orderId + " " + paymentId);
                }
            }, paymentId -> {
                System.out.println("PAID " + paymentId + " " + Instant.now());
                if (mode == Mode.CRASH_AFTER_PAID) {
                    halt("AFTER_PAID " + orderId + " " + paymentId);
                }
            });
            System.out.println("RETURNED " + result + " " + Instant.now());
            System.out.println("CHECKOUT_SUCCESS " + orderId + " " + result);
        }
    }

    private static void halt(String marker) {
        System.out.println(marker);
        System.out.flush();
        Runtime.getRuntime().halt(137);
    }
}
