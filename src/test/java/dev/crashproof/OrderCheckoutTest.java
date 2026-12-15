package dev.crashproof;

import dev.crashproof.order.OrderRepository;
import dev.crashproof.order.OrderService;
import dev.crashproof.support.FakePaymentServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@Import(TestServices.class)
class OrderCheckoutTest {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    OrderService orders;

    @Autowired
    OrderRepository repository;

    @Autowired
    FakePaymentServer payments;

    @Test
    void checkoutCreatesOnePaidOrderAndOneMatchingCharge() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        UUID paymentId = orders.checkout(orderId, 50_000L);
        assertPaidOnce(orderId, paymentId);
    }

    @Test
    @Transactional
    void pendingOrderSurvivesCallerRollback() {
        String orderId = "ORD-" + UUID.randomUUID();
        repository.prepareCheckout(orderId, 50_000L);
        TestTransaction.flagForRollback();
        TestTransaction.end();

        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM orders
                WHERE order_id = ? AND amount_paise = 50000 AND status = 'PENDING' AND payment_id IS NULL
                """, Integer.class, orderId));
    }

    @Test
    void resumesPendingOrderWithOriginalAmount() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        repository.prepareCheckout(orderId, 50_000L);

        UUID paymentId = orders.checkout(orderId, 50_000L);

        assertPaidOnce(orderId, paymentId);
    }

    @Test
    void rejectsChangedAmountBeforeCharging() {
        String orderId = "ORD-" + UUID.randomUUID();
        repository.prepareCheckout(orderId, 50_000L);

        assertThrows(IllegalStateException.class, () -> orders.checkout(orderId, 60_000L));

        assertEquals(0, payments.chargeRequestsFor(orderId));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM charges WHERE order_id = ?", Integer.class, orderId));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM orders
                WHERE order_id = ? AND status = 'PENDING' AND amount_paise = 50000
                """, Integer.class, orderId));
    }

    @Test
    void paidRetryReturnsOriginalPaymentIdWithoutAnotherRequest() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        UUID paymentId = orders.checkout(orderId, 50_000L);

        assertEquals(paymentId, orders.checkout(orderId, 50_000L));

        assertEquals(1, payments.chargeRequestsFor(orderId));
        assertPaidOnce(orderId, paymentId);
    }

    @Test
    void rejectsChangedAmountForPaidOrderWithoutAnotherRequest() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        UUID paymentId = orders.checkout(orderId, 50_000L);

        assertThrows(IllegalStateException.class, () -> orders.checkout(orderId, 60_000L));

        assertEquals(1, payments.chargeRequestsFor(orderId));
        assertPaidOnce(orderId, paymentId);
    }

    private void assertPaidOnce(String orderId, UUID paymentId) {
        var orderRows = jdbc.queryForList(
                "SELECT status, payment_id, amount_paise FROM orders WHERE order_id = ?", orderId);
        assertEquals(List.of(Map.of("status", "PAID", "payment_id", paymentId, "amount_paise", 50_000L)),
                orderRows);

        var charges = jdbc.queryForList(
                "SELECT payment_id, amount_paise FROM charges WHERE order_id = ?", orderId);
        assertEquals(List.of(Map.of("payment_id", paymentId, "amount_paise", 50_000L)), charges);
    }
}
