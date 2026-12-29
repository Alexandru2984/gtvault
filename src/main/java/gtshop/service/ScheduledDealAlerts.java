package gtshop.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Emite notificări deduplicate la pornirea ofertelor flash programate în avans.
 * Fiecare ofertă este marcată atomic prin {@code notified_at} în aceeași tranzacție cu notificările;
 * un eșec tranzitoriu face rollback și va fi reîncercat la următorul ciclu.
 */
@Component
public class ScheduledDealAlerts {
    private static final Logger log = LoggerFactory.getLogger(ScheduledDealAlerts.class);
    private final JdbcTemplate jdbc;
    private final WishlistAlerts wishlistAlerts;
    private final TimeService time;
    private final TransactionTemplate tx;

    public ScheduledDealAlerts(JdbcTemplate jdbc, WishlistAlerts wishlistAlerts, TimeService time,
                               PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.wishlistAlerts = wishlistAlerts;
        this.time = time;
        this.tx = new TransactionTemplate(manager);
        this.tx.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
    }

    @Scheduled(fixedDelayString = "${rewardhub.deals-alerts-delay-ms:60000}",
            initialDelayString = "${rewardhub.deals-alerts-delay-ms:60000}")
    public int dispatchDueDeals() {
        Instant now = time.now();
        Timestamp ts = Timestamp.from(now);
        List<String> dueIds = jdbc.queryForList("""
                SELECT d.id FROM flash_deals d JOIN rewards r ON r.id = d.reward_id
                WHERE d.notified_at IS NULL AND d.starts_at <= ? AND d.ends_at > ?
                  AND d.sold_quantity < d.max_quantity AND r.active AND r.stock_count > 0
                ORDER BY d.starts_at, d.id LIMIT 25
                """, String.class, ts, ts);
        int dispatched = 0;
        for (String dealId : dueIds) {
            try {
                Boolean sent = tx.execute(status -> claimAndNotify(dealId, ts));
                if (Boolean.TRUE.equals(sent)) {
                    dispatched++;
                }
            } catch (RuntimeException e) {
                log.warn("Notificarea ofertei programate {} amanata ({})", dealId, e.getClass().getSimpleName());
            }
        }
        return dispatched;
    }

    private boolean claimAndNotify(String dealId, Timestamp now) {
        var rows = jdbc.queryForList("""
                UPDATE flash_deals d SET notified_at = ?
                FROM rewards r
                WHERE d.id = ? AND d.notified_at IS NULL AND d.starts_at <= ? AND d.ends_at > ?
                  AND d.sold_quantity < d.max_quantity AND r.id = d.reward_id AND r.active AND r.stock_count > 0
                RETURNING d.reward_id, r.name, d.discount_percent
                """, now, dealId, now, now);
        if (rows.isEmpty()) {
            return false;
        }
        var row = rows.getFirst();
        wishlistAlerts.dealStarted((String) row.get("reward_id"), (String) row.get("name"),
                ((Number) row.get("discount_percent")).intValue());
        return true;
    }
}
