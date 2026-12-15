package dev.crashproof.order;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class OrderRepository {
    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void createOrResumePending(String orderId, long amountPaise) {
        int inserted = jdbc.update("""
                INSERT INTO orders (order_id, amount_paise, status) VALUES (?, ?, 'PENDING')
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, amountPaise);
        if (inserted == 1) {
            return;
        }

        Boolean canResume = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM orders
                    WHERE order_id = ? AND amount_paise = ? AND status = 'PENDING'
                )
                """, Boolean.class, orderId, amountPaise);
        if (!Boolean.TRUE.equals(canResume)) {
            throw new IllegalStateException("Cannot resume order " + orderId + " with this amount and status");
        }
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
