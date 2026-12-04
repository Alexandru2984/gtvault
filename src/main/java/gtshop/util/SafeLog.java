package gtshop.util;

import java.util.Arrays;
import java.util.UUID;
import org.slf4j.Logger;

/** Păstrează locul erorii și un cod de corelare, fără mesaje/cauze care pot conține rânduri SQL sau secrete. */
public final class SafeLog {
    private SafeLog() {}

    public static String failure(Logger logger, String event, Throwable failure) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        logger.error("{} [{}] type={} at={}", event, id, failure.getClass().getName(),
                Arrays.toString(failure.getStackTrace()));
        return id;
    }
}
