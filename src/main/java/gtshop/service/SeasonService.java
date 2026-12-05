package gtshop.service;

import gtshop.game.Tiers;
import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.util.AvatarCatalog;
import gtshop.web.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sezoane lunare: la sfarsitul fiecarei luni (Europe/Bucharest) primii membri dupa XP-ul castigat
 * in luna respectiva primesc AP si raman in arhiva publica. Inchiderea este idempotenta: randul
 * sezonului, rezultatele si creditarile se scriu in aceeasi tranzactie, iar un sezon deja inchis
 * nu mai poate fi procesat a doua oara.
 */
@Service
public class SeasonService {
    private static final Logger log = LoggerFactory.getLogger(SeasonService.class);
    /** Primul sezon cu premii. Lunile anterioare nu sunt inchise retroactiv. */
    public static final YearMonth FIRST_SEASON = YearMonth.of(2026, 11);
    /** XP minim in luna pentru a intra in clasamentul cu premii. */
    public static final int MIN_XP = 300;
    public static final List<Integer> PRIZES = List.of(500, 300, 200, 100, 100, 100, 100, 100, 100, 100);
    private static final int ARCHIVE_SIZE = 12;
    private static final Locale RO = Locale.forLanguageTag("ro");

    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final NotificationService notifications;
    private final TimeService time;

    public SeasonService(JdbcTemplate jdbc, WalletService wallet, NotificationService notifications, TimeService time) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.notifications = notifications;
        this.time = time;
    }

    public record Standing(int rank, String id, String name, String avatar, String tierIcon, long xp, int prize) {}

    public static String label(YearMonth month) {
        String name = month.getMonth().getDisplayName(TextStyle.FULL_STANDALONE, RO);
        return name.substring(0, 1).toUpperCase(RO) + name.substring(1) + " " + month.getYear();
    }

    private Instant start(YearMonth month) {
        return month.atDay(1).atStartOfDay(time.zone()).toInstant();
    }

    private Instant end(YearMonth month) {
        return start(month.plusMonths(1));
    }

    private YearMonth currentMonth() {
        return YearMonth.from(time.today());
    }

    /** Inchide toate lunile terminate si neinchise; dupa o oprire mai lunga le ia pe rand. */
    @Transactional
    public int closeFinished() {
        int closed = 0;
        for (YearMonth m = FIRST_SEASON; m.isBefore(currentMonth()); m = m.plusMonths(1)) {
            if (close(m)) {
                closed++;
            }
        }
        return closed;
    }

    private boolean close(YearMonth month) {
        String id = month.toString();
        Instant from = start(month);
        Instant to = end(month);
        // Revendicarea sezonului: doar o tranzactie poate insera randul; celelalte asteapta si nu fac nimic.
        int claimed = jdbc.update("""
                INSERT INTO leaderboard_seasons (id, starts_at, ends_at, closed_at, participants)
                VALUES (?, ?, ?, ?, 0) ON CONFLICT (id) DO NOTHING
                """, id, Timestamp.from(from), Timestamp.from(to), Timestamp.from(time.now()));
        if (claimed == 0) {
            return false;
        }
        Object[] window = {Timestamp.from(from), Timestamp.from(to)};
        String types = String.join(",", Collections.nCopies(TxType.XP_TYPES.size(), "?"));
        List<Object> args = new ArrayList<>(List.of(window));
        args.addAll(TxType.XP_TYPES);
        Integer participants = jdbc.queryForObject("""
                SELECT count(DISTINCT t.user_id) FROM point_transactions t JOIN users u ON u.id = t.user_id
                WHERE t.created_at >= ? AND t.created_at < ? AND t.amount > 0 AND t.type IN (%s)
                  AND u.banned = false AND u.role <> 'ADMIN' AND u.email_verified_at IS NOT NULL
                """.formatted(types), Integer.class, args.toArray());
        jdbc.update("UPDATE leaderboard_seasons SET participants = ? WHERE id = ?", participants == null ? 0 : participants, id);

        List<Object> topArgs = new ArrayList<>(args);
        topArgs.add(MIN_XP);
        topArgs.add(PRIZES.size());
        List<Object[]> top = jdbc.query("""
                SELECT t.user_id, sum(t.amount) AS xp, max(t.created_at) AS last_at
                FROM point_transactions t JOIN users u ON u.id = t.user_id
                WHERE t.created_at >= ? AND t.created_at < ? AND t.amount > 0 AND t.type IN (%s)
                  AND u.banned = false AND u.role <> 'ADMIN' AND u.email_verified_at IS NOT NULL
                GROUP BY t.user_id HAVING sum(t.amount) >= ?
                ORDER BY xp DESC, last_at ASC, t.user_id ASC
                LIMIT ?
                """.formatted(types), (rs, i) -> new Object[] {rs.getString("user_id"), rs.getLong("xp")}, topArgs.toArray());

        // Blocari in ordinea id-urilor, ca in restul aplicatiei, pentru a evita deadlock-uri.
        List<Object[]> lockOrder = new ArrayList<>(top);
        lockOrder.sort((a, b) -> ((String) a[0]).compareTo((String) b[0]));
        Map<String, UserProfile> locked = new LinkedHashMap<>();
        for (Object[] row : lockOrder) {
            locked.put((String) row[0], wallet.lockForAdmin((String) row[0]));
        }
        String label = label(month);
        for (int i = 0; i < top.size(); i++) {
            String userId = (String) top.get(i)[0];
            UserProfile winner = locked.get(userId);
            if (winner.isBanned() || winner.isAdmin() || !winner.isEmailVerified()) continue;
            long xp = (Long) top.get(i)[1];
            int rank = i + 1;
            int prize = PRIZES.get(i);
            jdbc.update("INSERT INTO season_results (season_id, user_id, rank, xp, prize) VALUES (?, ?, ?, ?, ?)",
                    id, userId, rank, xp, prize);
            wallet.credit(locked.get(userId), prize, TxType.SEASON_PRIZE, "Locul " + rank + " în sezonul " + label);
            String icon = rank == 1 ? "🏆" : rank == 2 ? "🥈" : rank == 3 ? "🥉" : "🎖️";
            notifications.notify(userId, "SEASON", icon + " Locul " + rank + " în sezonul " + label,
                    "Ai strâns " + xp + " XP luna trecută și ai primit " + prize + " AP. Noul sezon a început — succes!",
                    icon, "#/clasament?sezon=" + id);
        }
        log.info("Sezonul {} inchis: {} participanti, {} premiati", id, participants, top.size());
        return true;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(Optional<String> meId) {
        YearMonth now = currentMonth();
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("id", now.toString());
        current.put("label", label(now));
        current.put("startsAt", start(now));
        current.put("endsAt", end(now));
        current.put("minXp", MIN_XP);
        current.put("prizes", PRIZES);
        current.put("prizePool", PRIZES.stream().mapToInt(Integer::intValue).sum());

        List<Map<String, Object>> past = new ArrayList<>();
        List<Object[]> seasons = jdbc.query(
                "SELECT id, participants FROM leaderboard_seasons ORDER BY id DESC LIMIT ?",
                (rs, i) -> new Object[] {rs.getString("id"), rs.getInt("participants")}, ARCHIVE_SIZE);
        for (Object[] s : seasons) {
            String id = (String) s[0];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("label", label(YearMonth.parse(id)));
            m.put("participants", s[1]);
            m.put("podium", standings(id, 3));
            past.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("current", current);
        res.put("past", past);
        meId.ifPresent(id -> res.put("mine", jdbc.query("""
                SELECT season_id, rank, xp, prize FROM season_results WHERE user_id = ? ORDER BY season_id DESC LIMIT ?
                """, (rs, i) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("seasonId", rs.getString("season_id"));
                    r.put("label", label(YearMonth.parse(rs.getString("season_id"))));
                    r.put("rank", rs.getInt("rank"));
                    r.put("xp", rs.getLong("xp"));
                    r.put("prize", rs.getInt("prize"));
                    return r;
                }, id, ARCHIVE_SIZE)));
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> season(String id) {
        YearMonth month;
        try {
            month = id == null || !id.matches("\\d{4}-\\d{2}") ? null : YearMonth.parse(id);
        } catch (RuntimeException e) {
            month = null;
        }
        if (month == null) {
            throw ApiException.badRequest("Sezon invalid. Folosește formatul AAAA-LL.");
        }
        var rows = jdbc.query("SELECT participants, closed_at FROM leaderboard_seasons WHERE id = ?",
                (rs, i) -> new Object[] {rs.getInt("participants"), rs.getTimestamp("closed_at").toInstant()}, id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Sezonul nu a fost încă închis sau nu există.");
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", id);
        res.put("label", label(month));
        res.put("startsAt", start(month));
        res.put("endsAt", end(month));
        res.put("participants", rows.get(0)[0]);
        res.put("closedAt", rows.get(0)[1]);
        res.put("standings", standings(id, PRIZES.size()));
        return res;
    }

    private List<Standing> standings(String seasonId, int limit) {
        return jdbc.query("""
                SELECT r.rank, r.xp, r.prize, u.id, u.name, u.avatar, u.total_points_earned
                FROM season_results r JOIN users u ON u.id = r.user_id
                WHERE r.season_id = ? AND u.banned = false
                ORDER BY r.rank LIMIT ?
                """, (rs, i) -> new Standing(rs.getInt("rank"), rs.getString("id"), rs.getString("name"),
                AvatarCatalog.safe(rs.getString("avatar")), Tiers.forXp(rs.getInt("total_points_earned")).icon(),
                rs.getLong("xp"), rs.getInt("prize")), seasonId, limit);
    }
}
