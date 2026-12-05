package gtshop.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gtshop.util.SafeLog;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

class ErrorLoggingTest {
    private static final String PRIVATE = "synthetic-secret-and-address@rewardhub.test";

    @Test
    void databaseAndNestedExceptionValuesStayOutOfLogsAndResponses() {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            GlobalExceptionHandler handler = new GlobalExceptionHandler();
            var conflict = handler.handleIntegrity(new DataIntegrityViolationException(PRIVATE, new SQLException(PRIVATE)));
            var failure = handler.handleGeneric(new IllegalStateException(PRIVATE, new SQLException(PRIVATE)));
            var unavailable = handler.handleDatabaseUnavailable(new org.springframework.dao.QueryTimeoutException(
                    PRIVATE, new SQLException(PRIVATE)));
            var lock = handler.handleUncategorizedSql(new org.springframework.jdbc.UncategorizedSQLException(
                    PRIVATE, PRIVATE, new SQLException(PRIVATE, "55P03")));

            assertThat(conflict.getStatusCode().value()).isEqualTo(409);
            assertThat(failure.getStatusCode().value()).isEqualTo(500);
            assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
            assertThat(lock.getStatusCode().value()).isEqualTo(409);
            assertThat(conflict.getBody().toString()).doesNotContain(PRIVATE);
            assertThat(failure.getBody().toString()).doesNotContain(PRIVATE);
            assertThat(unavailable.getBody().toString()).doesNotContain(PRIVATE);
            assertThat(lock.getBody().toString()).doesNotContain(PRIVATE);
            assertThat(appender.list).hasSize(3).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(PRIVATE);
                assertThat(event.getThrowableProxy()).isNull();
            });
            String loggedId = appender.list.get(1).getFormattedMessage().split("\\[")[1].split("]")[0];
            assertThat(failure.getBody().get("message").toString()).contains(loggedId);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void backgroundFailureKeepsTheCallSiteWithoutAnUnsafeThrowable() {
        Logger logger = (Logger) LoggerFactory.getLogger(ErrorLoggingTest.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String id = SafeLog.failure(logger, "Scheduled task failed", new IllegalArgumentException(PRIVATE));
            assertThat(id).matches("[a-f0-9]{8}");
            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getFormattedMessage()).contains(id, "ErrorLoggingTest", "IllegalArgumentException")
                        .doesNotContain(PRIVATE);
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
