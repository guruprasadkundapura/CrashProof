package dev.crashproof;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@Import(TestServices.class)
class PostgresConnectionTest {

    @Test
    void connectsToTheTestDatabase(@Autowired JdbcTemplate jdbc) {
        assertEquals("crashproof_test", jdbc.queryForObject("select current_database()", String.class));
    }
}
