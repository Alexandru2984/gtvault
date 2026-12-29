package gtshop.service;

import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Notificari pentru cei care au un produs in wishlist: cand intra intr-o oferta flash sau revine in stoc.
 * Inserarea se face intr-o singura instructiune (fara a incarca lista de utilizatori in memorie).
 */
@Component
public class WishlistAlerts {
    private static final String INSERT = """
            INSERT INTO notifications (id, user_id, type, title, body, icon, link, is_read, created_at)
            SELECT 'ntf-' || replace(gen_random_uuid()::text, '-', ''), targets.user_id, 'WISHLIST', ?, ?, ?, ?, false, ?
            FROM (
                SELECT user_id FROM wishlist_items WHERE reward_id = ?
                UNION
                SELECT user_id FROM saving_goals WHERE reward_id = ?
            ) targets
            JOIN users u ON u.id = targets.user_id
            LEFT JOIN notification_preferences p ON p.user_id = targets.user_id
            WHERE NOT u.banned""";

    private final JdbcTemplate jdbc;
    private final TimeService time;

    public WishlistAlerts(JdbcTemplate jdbc, TimeService time) {
        this.jdbc = jdbc;
        this.time = time;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int dealStarted(String rewardId, String rewardName, int discountPercent) {
        return jdbc.update(INSERT + " AND coalesce(p.wishlist_sales, true)", truncate("⚡ -" + discountPercent + "% la " + rewardName, 140),
                "Un produs urmărit în favorite sau ca obiectiv e în ofertă flash. Stoc limitat!", "⚡",
                "#/produs/" + rewardId, Timestamp.from(time.now()), rewardId, rewardId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int backInStock(String rewardId, String rewardName) {
        return jdbc.update(INSERT + " AND coalesce(p.wishlist_stock, true)", truncate("📦 " + rewardName + " e din nou în stoc", 140),
                "Produsul urmărit în favorite sau ca obiectiv poate fi comandat din nou.", "📦",
                "#/produs/" + rewardId, Timestamp.from(time.now()), rewardId, rewardId);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
