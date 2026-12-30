package gtshop.service;

import gtshop.model.TxType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Activity signals used by anti-abuse eligibility rules. Only XP-earning ledger entries count, so admin
 * adjustments, refunds or gifts cannot satisfy an activity threshold.
 */
@Component
public class ActivityEligibility {
    /** Constants from code, never from the request. */
    private static final String XP_IN = String.join(", ", TxType.XP_TYPES.stream().map(t -> "'" + t + "'").toList());

    private final JdbcTemplate jdbc;
    private final TimeService time;

    public ActivityEligibility(JdbcTemplate jdbc, TimeService time) {
        this.jdbc = jdbc;
        this.time = time;
    }

    public int activityDays(String userId) {
        Integer days = jdbc.queryForObject("SELECT count(DISTINCT (created_at AT TIME ZONE ?)::date) FROM point_transactions WHERE user_id = ? AND amount > 0 AND type IN ("
                + XP_IN + ")", Integer.class, time.zone().getId(), userId);
        return days == null ? 0 : days;
    }
}
