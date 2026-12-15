package dev.crashproof.order;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class OrderRepository {
    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Return the saved payment ID for a paid order, or empty if payment is pending. */
    public Optional<UUID> prepareCheckout(String orderId, long amountPaise) {
        int inserted = jdbc.update("""
                INSERT INTO orders (order_id, amount_paise, status) VALUES (?, ?, 'PENDING')
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, amountPaise);
        if (inserted == 1) {
            return Optional.empty();
        }

        var paymentIds = jdbc.queryForList("""
                SELECT payment_id FROM orders WHERE order_id = ? AND amount_paise = ?
                """, UUID.class, orderId, amountPaise);
        if (paymentIds.isEmpty()) {
            throw new IllegalStateException("Order " + orderId + " does not match this amount");
        }
        // The orders constraint allows a null payment ID only for PENDING orders.
        return Optional.ofNullable(paymentIds.getFirst());
    }

    public void markPaid(String orderId, UUID paymentId) {
        int updated = jdbc.update("""
                UPDATE orders SET status = 'PAID', payment_id = ?
                WHERE order_id = ? AND status = 'PENDING'
                """, paymentId, orderId);
        if (updated != 1) {
            throw new IllegalStateException("Expected one pending order for " + orderId);
        }
    }
}
