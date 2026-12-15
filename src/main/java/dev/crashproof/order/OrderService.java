package dev.crashproof.order;

import dev.crashproof.payment.PaymentClient;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payments;

    public OrderService(OrderRepository orders, PaymentClient payments) {
        this.orders = orders;
        this.payments = payments;
    }

    public UUID checkout(String orderId, long amountPaise) throws IOException, InterruptedException {
        return checkout(orderId, amountPaise, paymentId -> {});
    }

    public UUID checkout(String orderId, long amountPaise, Consumer<UUID> afterPayment)
            throws IOException, InterruptedException {
        return checkout(orderId, amountPaise, () -> {}, afterPayment);
    }

    public UUID checkout(String orderId, long amountPaise, Runnable afterPending, Consumer<UUID> afterPayment)
            throws IOException, InterruptedException {
        return checkout(orderId, amountPaise, afterPending, afterPayment, paymentId -> {});
    }

    public UUID checkout(String orderId, long amountPaise, Runnable afterPending,
                         Consumer<UUID> afterPayment, Consumer<UUID> afterPaid)
            throws IOException, InterruptedException {
        Objects.requireNonNull(afterPending);
        Objects.requireNonNull(afterPayment);
        Objects.requireNonNull(afterPaid);
        if (orderId == null || !orderId.matches("[A-Za-z0-9_-]{1,64}") || amountPaise <= 0) {
            throw new IllegalArgumentException("Expected a valid sample order ID and a positive amount in paise");
        }

        var savedPayment = orders.prepareCheckout(orderId, amountPaise);
        if (savedPayment.isPresent()) {
            return savedPayment.get();
        }

        afterPending.run();
        UUID paymentId = payments.charge(orderId, amountPaise);
        afterPayment.accept(paymentId);
        orders.markPaid(orderId, paymentId);
        afterPaid.accept(paymentId);
        return paymentId;
    }
}
