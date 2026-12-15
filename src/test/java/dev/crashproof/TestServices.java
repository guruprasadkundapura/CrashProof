package dev.crashproof;

import dev.crashproof.support.FakePaymentServer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;

@TestConfiguration(proxyBeanMethods = false)
@Profile("!checkout-child")
class TestServices {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:17-alpine")
                .withDatabaseName("crashproof_test")
                .withInitScripts("schema.sql", "payments.sql");
    }

    @Bean
    FakePaymentServer fakePayments(JdbcTemplate jdbc) throws IOException {
        return new FakePaymentServer(jdbc);
    }

    @Bean
    DynamicPropertyRegistrar paymentPort(FakePaymentServer payments) {
        return registry -> registry.add("crashproof.fake-payment-port", () -> payments.chargesUri().getPort());
    }
}
