package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.model.TxType;
import gtshop.security.AuthUser;
import gtshop.security.JwtTokenProvider;
import gtshop.service.WalletService;
import gtshop.support.AbstractIntegrationTest;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@Import(DatabaseLimitsIntegrationTest.Fixtures.class)
class DatabaseLimitsIntegrationTest extends AbstractIntegrationTest {
    @Autowired JwtTokenProvider tokens;

    private void assertLimits(Connection connection) throws Exception {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(
                "SELECT current_setting('lock_timeout'), current_setting('statement_timeout'), "
                        + "current_setting('idle_in_transaction_session_timeout')")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString(1)).isEqualTo("5s");
            assertThat(result.getString(2)).isEqualTo("10s");
            assertThat(result.getString(3)).isEqualTo("15s");
        }
    }

    @Test
    void distinctPhysicalConnectionsReceiveTheLimitsWithoutChangingTheServerDefaults() throws Exception {
        try (var first = jdbc.getDataSource().getConnection(); var second = jdbc.getDataSource().getConnection()) {
            assertLimits(first);
            assertLimits(second);
        }
        var pool = (com.zaxxer.hikari.HikariDataSource) jdbc.getDataSource();
        try (var direct = java.sql.DriverManager.getConnection(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
                var statement = direct.createStatement(); var result = statement.executeQuery(
                        "SELECT current_setting('lock_timeout'), current_setting('statement_timeout'), "
                                + "current_setting('idle_in_transaction_session_timeout')")) {
            assertThat(result.next()).isTrue();
            for (int i = 1; i <= 3; i++) assertThat(result.getString(i)).isEqualTo("0");
        }
    }

    private int ledger(TestUser user) {
        return jdbc.queryForObject("SELECT count(*) FROM point_transactions WHERE user_id = ?", Integer.class, user.id());
    }

    @Test
    void realStatementDeadlineRollsBackAFlushedWalletDebitAndTheNextRequestSucceeds() throws Exception {
        TestUser user = register();
        int before = points(user), entries = ledger(user);
        long start = System.nanoTime();
        var result = mvc.perform(postJson("/api/qa/database/statement", user, null))
                .andExpect(status().isServiceUnavailable()).andReturn();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(9), Duration.ofSeconds(17));
        assertThat(readJson(result).path("error").asText()).isEqualTo("SERVICE_BUSY");
        assertThat(result.getResponse().getHeader("Retry-After")).isEqualTo("3");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("pg_sleep", "SELECT", "PSQLException");
        assertThat(points(user)).isEqualTo(before);
        assertThat(ledger(user)).isEqualTo(entries);
        mvc.perform(postJson("/api/qa/database/succeed", user, null)).andExpect(status().isOk());
        assertThat(points(user)).isEqualTo(before - 10);
        assertThat(ledger(user)).isEqualTo(entries + 1);
    }

    @Test
    void lockCancellationAlsoRollsBackTheAlreadyFlushedDebit() throws Exception {
        TestUser user = register(), locked = register();
        int before = points(user), entries = ledger(user);
        try (var connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.prepareStatement("SELECT id FROM users WHERE id = ? FOR UPDATE")) {
                    statement.setString(1, locked.id());
                    statement.executeQuery().close();
                }
                var response = mvc.perform(postJson("/api/qa/database/lock", user, Map.of("id", locked.id())))
                        .andExpect(status().isConflict()).andReturn();
                assertThat(readJson(response).path("error").asText()).isEqualTo("BUSY");
                assertThat(points(user)).isEqualTo(before);
                assertThat(ledger(user)).isEqualTo(entries);
            } finally { connection.rollback(); }
        }
        mvc.perform(postJson("/api/qa/database/succeed", user, null)).andExpect(status().isOk());
        assertThat(points(user)).isEqualTo(before - 10);
    }

    @Test
    void authenticationLockHasARealDeadlineAndDoesNotReachTheMutation() throws Exception {
        TestUser user = register();
        int before = points(user), entries = ledger(user);
        String id = tokens.parse(user.token()).orElseThrow().sessionId();
        try (var connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.prepareStatement("SELECT id FROM user_sessions WHERE id = ? FOR UPDATE")) {
                    statement.setString(1, id);
                    statement.executeQuery().close();
                }
                long start = System.nanoTime();
                var response = mvc.perform(postJson("/api/qa/database/succeed", user, null))
                        .andExpect(status().isServiceUnavailable()).andReturn();
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(9));
                assertThat(readJson(response).path("error").asText()).isEqualTo("SERVICE_BUSY");
                assertThat(response.getResponse().getContentAsString()).doesNotContain(id, user.id(), "SQL", "Exception");
                assertThat(points(user)).isEqualTo(before);
                assertThat(ledger(user)).isEqualTo(entries);
            } finally { connection.rollback(); }
        }
        mvc.perform(postJson("/api/qa/database/succeed", user, null)).andExpect(status().isOk());
        assertThat(points(user)).isEqualTo(before - 10);
    }

    @Test
    void abandonedTransactionIsTerminatedAndItsUncommittedChangeIsLost() throws Exception {
        TestUser user = register();
        int before = points(user);
        try (var connection = jdbc.getDataSource().getConnection()) {
            assertLimits(connection);
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                // Scurtam numai aceasta tranzactie sintetica; valoarea implicita reala a fost verificata.
                statement.execute("SET LOCAL idle_in_transaction_session_timeout = '200ms'");
                try (var update = connection.prepareStatement("UPDATE users SET activity_points = 0 WHERE id = ?")) {
                    update.setString(1, user.id());
                    update.executeUpdate();
                }
                Thread.sleep(500);
                assertThatThrownBy(() -> statement.execute("SELECT 1")).isInstanceOf(SQLException.class);
            }
        }
        assertThat(points(user)).isEqualTo(before);
        try (var replacement = jdbc.getDataSource().getConnection()) { assertLimits(replacement); }
        mvc.perform(getAs("/api/user/me", user)).andExpect(status().isOk());
    }

    @TestConfiguration
    static class Fixtures {
        @Bean ProbeController databaseProbe(WalletService wallet, JdbcTemplate jdbc, EntityManager entityManager) {
            return new ProbeController(wallet, jdbc, entityManager);
        }
    }

    /** Endpointurile exista exclusiv in acest context de test, niciodata in JAR-ul publicat. */
    @RestController
    @org.springframework.boot.test.context.TestComponent
    static class ProbeController {
        private final WalletService wallet;
        private final JdbcTemplate jdbc;
        private final EntityManager entityManager;

        ProbeController(WalletService wallet, JdbcTemplate jdbc, EntityManager entityManager) {
            this.wallet = wallet;
            this.jdbc = jdbc;
            this.entityManager = entityManager;
        }

        private void debit(AuthUser user) {
            wallet.debit(wallet.lock(user.id()), 10, TxType.ORDER_PAYMENT, "Synthetic timeout probe");
            entityManager.flush();
        }

        @PostMapping("/api/qa/database/statement")
        @Transactional
        public Map<String, Boolean> statement(@AuthenticationPrincipal AuthUser user) {
            debit(user);
            jdbc.execute("SELECT pg_sleep(30)");
            return Map.of("success", true);
        }

        @PostMapping("/api/qa/database/lock")
        @Transactional
        public Map<String, Boolean> lock(@AuthenticationPrincipal AuthUser user,
                @org.springframework.web.bind.annotation.RequestBody Map<String, String> body) {
            debit(user);
            jdbc.execute("SET LOCAL lock_timeout = '150ms'");
            jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", body.get("id"));
            return Map.of("success", true);
        }

        @PostMapping("/api/qa/database/succeed")
        @Transactional
        public Map<String, Boolean> succeed(@AuthenticationPrincipal AuthUser user) {
            debit(user);
            return Map.of("success", true);
        }
    }
}
