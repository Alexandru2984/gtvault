package gtshop.service;

import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.util.AvatarCatalog;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
 * Provocarea saptamanala de breasla: un obiectiv comun, acelasi tip pentru toate breslele, cu tinta
 * proportionala cu membrii activi. Contributia se calculeaza din jurnalul de puncte, dupa breasla
 * din momentul fiecarei miscari. La inchiderea saptamanii, membrii care au contribuit suficient la
 * o breasla care si-a atins tinta primesc AP — cel mult un premiu pe saptamana pentru fiecare membru.
 */
@Service
public class GuildChallengeService {
    private static final Logger log = LoggerFactory.getLogger(GuildChallengeService.class);
    public static final int REWARD = 150;
    private static final int TOP_CONTRIBUTORS = 5;
    private static final int ACTIVE_WINDOW_DAYS = 28;
    private static final LocalDate ROTATION_ORIGIN = LocalDate.of(2024, 1, 1); // o zi de luni

    /** Tipurile de provocari; contributia este suma XP-ului sau numarul de actiuni. */
    public enum Kind {
        XP("Strângeți împreună %s XP", "XP", "Tot XP-ul câștigat de membri în această săptămână contează.",
                TxType.XP_TYPES, 50, 250, 1_000, 50),
        QUIZ("Răspundeți corect la %s quiz-uri", "quiz-uri corecte", "Fiecare quiz zilnic rezolvat corect contează o dată.",
                List.of(TxType.QUIZ_REWARD.name()), 1, 3, 10, 5),
        WORDLE("Ghiciți %s cuvinte Tech Wordle", "cuvinte ghicite", "Fiecare cuvânt Tech Wordle ghicit contează o dată.",
                List.of(TxType.WORDLE_REWARD.name()), 1, 3, 10, 5),
        DAILY("Adunați %s zile de prezență", "zile de prezență", "Fiecare zi în care un membru revendică recompensa zilnică contează o dată.",
                List.of(TxType.DAILY_STREAK.name()), 2, 4, 15, 5),
        QUEST("Finalizați %s misiuni", "misiuni", "Fiecare misiune finalizată și revendicată contează o dată.",
                List.of(TxType.QUEST_REWARD.name()), 1, 3, 10, 5);

        final String title;
        final String unit;
        final String description;
        final List<String> types;
        final int minContribution;
        final int perActiveMember;
        final int floor;
        final int step;

        Kind(String title, String unit, String description, List<String> types, int minContribution,
             int perActiveMember, int floor, int step) {
            this.title = title;
            this.unit = unit;
            this.description = description;
            this.types = types;
            this.minContribution = minContribution;
            this.perActiveMember = perActiveMember;
            this.floor = floor;
            this.step = step;
        }

        /** Tinta: proportionala cu membrii activi, rotunjita in sus, niciodata sub prag. */
        public int target(int activeMembers) {
            long raw = (long) activeMembers * perActiveMember;
            long rounded = (raw + step - 1) / step * step;
            return (int) Math.max(floor, rounded);
        }

        /** Titlul cu numarul in forma romaneasca: „1.000 XP”, „10 misiuni”, dar „20 de misiuni”. */
        public String title(int target) {
            String number = String.format(Locale.ROOT, "%,d", target).replace(',', '.');
            int lastTwo = target % 100;
            boolean de = this != XP && target >= 20 && (lastTwo == 0 || lastTwo >= 20);
            return title.formatted(de ? number + " de" : number);
        }

        public int minContribution() {
            return minContribution;
        }
    }

    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final NotificationService notifications;
    private final TimeService time;

    public GuildChallengeService(JdbcTemplate jdbc, WalletService wallet, NotificationService notifications, TimeService time) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.notifications = notifications;
        this.time = time;
    }

    public static Kind kindFor(LocalDate weekStart) {
        long week = ChronoUnit.WEEKS.between(ROTATION_ORIGIN, weekStart);
        Kind[] kinds = Kind.values();
        return kinds[(int) Math.floorMod(week, kinds.length)];
    }

    private Instant start(LocalDate weekStart) {
        return weekStart.atStartOfDay(time.zone()).toInstant();
    }

    private Instant end(LocalDate weekStart) {
        return weekStart.plusWeeks(1).atStartOfDay(time.zone()).toInstant();
    }

    /** Creeaza provocarile saptamanii curente daca lipsesc; tinta ramane fixa pana la final. */
    @Transactional
    public void ensureCurrentWeek() {
        LocalDate week = time.weekStartDate();
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM guild_challenges WHERE week_start = ?",
                Integer.class, Date.valueOf(week));
        if (existing != null && existing >= GuildService.GUILDS.size()) {
            return;
        }
        Kind kind = kindFor(week);
        Instant from = start(week);
        Map<String, Integer> active = activeMembers(from);
        for (GuildService.Guild g : GuildService.GUILDS) {
            int members = active.getOrDefault(g.id(), 0);
            jdbc.update("""
                    INSERT INTO guild_challenges (week_start, guild_id, kind, target, active_members, reward, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (week_start, guild_id) DO NOTHING
                    """, Date.valueOf(week), g.id(), kind.name(), kind.target(members), members, REWARD, Timestamp.from(time.now()));
        }
    }

    /** Membrii cu XP in ultimele 4 saptamani dinaintea provocarii, dupa breasla lor curenta. */
    private Map<String, Integer> activeMembers(Instant weekStart) {
        String types = String.join(",", Collections.nCopies(TxType.XP_TYPES.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(weekStart.minus(ACTIVE_WINDOW_DAYS, ChronoUnit.DAYS)));
        args.add(Timestamp.from(weekStart));
        args.addAll(TxType.XP_TYPES);
        Map<String, Integer> res = new HashMap<>();
        jdbc.query("""
                SELECT coalesce(u.guild_id, ?) AS guild, count(*) AS members FROM users u
                WHERE NOT u.banned AND u.role <> 'ADMIN' AND u.email_verified_at IS NOT NULL AND EXISTS (
                    SELECT 1 FROM point_transactions t WHERE t.user_id = u.id AND t.created_at >= ? AND t.created_at < ?
                      AND t.amount > 0 AND t.type IN (%s))
                GROUP BY 1
                """.formatted(types), rs -> {
            res.put(rs.getString("guild"), rs.getInt("members"));
        }, prepend(GuildService.DEFAULT_GUILD, args).toArray());
        return res;
    }

    private static List<Object> prepend(Object first, List<Object> rest) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    /** Contributiile pe membru pentru o breasla si o saptamana, fara conturi suspendate sau administratori. */
    private Map<String, Long> contributions(Kind kind, String guildId, LocalDate week) {
        String types = String.join(",", Collections.nCopies(kind.types.size(), "?"));
        // Prezenta se numara pe zile calendaristice distincte; restul ca suma de XP sau numar de actiuni.
        String measure = switch (kind) {
            case XP -> "sum(t.amount)";
            case DAILY -> "count(DISTINCT (t.created_at AT TIME ZONE ?)::date)";
            default -> "count(*)";
        };
        List<Object> args = new ArrayList<>();
        if (kind == Kind.DAILY) {
            args.add(time.zone().getId());
        }
        args.addAll(List.of(guildId, Timestamp.from(start(week)), Timestamp.from(end(week))));
        args.addAll(kind.types);
        Map<String, Long> res = new LinkedHashMap<>();
        jdbc.query("""
                SELECT t.user_id, %s AS contribution, max(t.created_at) AS last_at
                FROM point_transactions t JOIN users u ON u.id = t.user_id
                WHERE t.guild_id = ? AND t.created_at >= ? AND t.created_at < ? AND t.amount > 0 AND t.type IN (%s)
                  AND NOT u.banned AND u.role <> 'ADMIN' AND u.email_verified_at IS NOT NULL
                GROUP BY t.user_id
                ORDER BY contribution DESC, last_at ASC, t.user_id ASC
                """.formatted(measure, types), rs -> {
            res.put(rs.getString("user_id"), rs.getLong("contribution"));
        }, args.toArray());
        return res;
    }

    // ------------------------------------------------------------------ inchidere

    /** Inchide saptamanile terminate. Toate breslele unei saptamani se inchid in aceeasi tranzactie. */
    @Transactional
    public int closeFinished() {
        LocalDate current = time.weekStartDate();
        List<LocalDate> weeks = jdbc.queryForList("""
                SELECT DISTINCT week_start FROM guild_challenges WHERE week_start < ? AND closed_at IS NULL ORDER BY week_start
                """, Date.class, Date.valueOf(current)).stream().map(Date::toLocalDate).toList();
        int closed = 0;
        for (LocalDate week : weeks) {
            if (closeWeek(week)) {
                closed++;
            }
        }
        return closed;
    }

    private record Claimed(String guildId, Kind kind, int target, int reward) {}

    private boolean closeWeek(LocalDate week) {
        // Revendicarea: doar o tranzactie marcheaza randurile; celelalte asteapta blocarea si nu gasesc nimic.
        List<Claimed> claimed = jdbc.query("""
                UPDATE guild_challenges SET closed_at = ? WHERE week_start = ? AND closed_at IS NULL
                RETURNING guild_id, kind, target, reward
                """, (rs, i) -> new Claimed(rs.getString("guild_id"), Kind.valueOf(rs.getString("kind")),
                rs.getInt("target"), rs.getInt("reward")), Timestamp.from(time.now()), Date.valueOf(week));
        if (claimed.isEmpty()) {
            return false;
        }
        // Pentru fiecare membru: breasla eligibila la care a contribuit cel mai mult.
        Map<String, String> bestGuild = new HashMap<>();
        Map<String, Long> bestContribution = new HashMap<>();
        Map<String, Claimed> byGuild = new HashMap<>();
        Map<String, Integer> rewardedPerGuild = new HashMap<>();
        for (Claimed c : claimed.stream().sorted(Comparator.comparing(Claimed::guildId)).toList()) {
            byGuild.put(c.guildId(), c);
            Map<String, Long> contribution = contributions(c.kind(), c.guildId(), week);
            long progress = contribution.values().stream().mapToLong(Long::longValue).sum();
            boolean completed = progress >= c.target();
            jdbc.update("UPDATE guild_challenges SET final_progress = ?, completed = ? WHERE week_start = ? AND guild_id = ?",
                    progress, completed, Date.valueOf(week), c.guildId());
            if (!completed) {
                continue;
            }
            contribution.forEach((userId, value) -> {
                if (value >= c.kind().minContribution && value > bestContribution.getOrDefault(userId, 0L)) {
                    bestGuild.put(userId, c.guildId());
                    bestContribution.put(userId, value);
                }
            });
        }
        List<String> winners = new ArrayList<>(bestGuild.keySet());
        Collections.sort(winners); // blocari in ordinea id-urilor, ca in restul aplicatiei
        for (String userId : winners) {
            UserProfile locked = wallet.lockForAdmin(userId);
            if (locked.isBanned() || locked.isAdmin() || !locked.isEmailVerified()) {
                continue;
            }
            Claimed c = byGuild.get(bestGuild.get(userId));
            GuildService.Guild guild = GuildService.byId(c.guildId());
            String guildName = guild == null ? c.guildId() : guild.icon() + " " + guild.name();
            jdbc.update("INSERT INTO guild_challenge_rewards (week_start, guild_id, user_id, contribution, prize) VALUES (?, ?, ?, ?, ?)",
                    Date.valueOf(week), c.guildId(), userId, bestContribution.get(userId), c.reward());
            if (c.reward() > 0) {
                wallet.credit(locked, c.reward(), TxType.GUILD_CHALLENGE, "Provocarea săptămânii · " + guildName);
            }
            notifications.notify(userId, "GUILD", "🛡️ Provocare îndeplinită: +" + c.reward() + " AP",
                    guildName + " a atins obiectivul „" + c.kind().title(c.target()) + "”. Mulțumim pentru contribuție!",
                    "🛡️", "#/bresle");
            rewardedPerGuild.merge(c.guildId(), 1, Integer::sum);
        }
        for (Claimed c : claimed) {
            jdbc.update("UPDATE guild_challenges SET rewarded_members = ? WHERE week_start = ? AND guild_id = ?",
                    rewardedPerGuild.getOrDefault(c.guildId(), 0), Date.valueOf(week), c.guildId());
        }
        log.info("Provocarile de breasla din saptamana {} au fost inchise; membri premiati: {}", week, winners.size());
        return true;
    }

    // ------------------------------------------------------------------ citire

    @Transactional
    public Map<String, Object> overview(Optional<String> viewer) {
        ensureCurrentWeek();
        LocalDate week = time.weekStartDate();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT guild_id, kind, target, active_members, reward FROM guild_challenges WHERE week_start = ?",
                Date.valueOf(week));
        Kind kind = rows.isEmpty() ? kindFor(week) : Kind.valueOf((String) rows.get(0).get("kind"));
        Map<String, Map<String, Object>> rowByGuild = new HashMap<>();
        rows.forEach(r -> rowByGuild.put((String) r.get("guild_id"), r));

        String me = viewer.orElse(null);
        // Administratorii nu participa, deci nu primesc o contributie proprie de urmarit.
        String myGuild = me == null ? null : jdbc.queryForList(
                "SELECT coalesce(guild_id, ?) FROM users WHERE id = ? AND NOT banned AND role <> 'ADMIN' AND email_verified_at IS NOT NULL",
                String.class, GuildService.DEFAULT_GUILD, me).stream().findFirst().orElse(null);
        Map<String, Object> mine = null;
        List<Map<String, Object>> guilds = new ArrayList<>();
        for (GuildService.Guild g : GuildService.GUILDS) {
            Map<String, Object> row = rowByGuild.get(g.id());
            if (row == null) {
                continue;
            }
            int target = ((Number) row.get("target")).intValue();
            Map<String, Long> contribution = contributions(kind, g.id(), week);
            long progress = contribution.values().stream().mapToLong(Long::longValue).sum();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.id());
            m.put("name", g.name());
            m.put("icon", g.icon());
            m.put("color", g.color());
            m.put("goal", kind.title(target));
            m.put("target", target);
            m.put("progress", progress);
            m.put("percent", (int) Math.min(100, progress * 100 / target));
            m.put("completed", progress >= target);
            m.put("activeMembers", ((Number) row.get("active_members")).intValue());
            m.put("contributors", contribution.size());
            m.put("eligibleContributors", contribution.values().stream().filter(v -> v >= kind.minContribution).count());
            m.put("topContributors", top(contribution, me));
            guilds.add(m);
            if (g.id().equals(myGuild)) {
                long value = contribution.getOrDefault(me, 0L);
                mine = new LinkedHashMap<>();
                mine.put("guildId", g.id());
                mine.put("contribution", value);
                mine.put("eligible", value >= kind.minContribution);
                mine.put("missing", Math.max(0, kind.minContribution - value));
                List<String> order = new ArrayList<>(contribution.keySet());
                mine.put("rank", order.indexOf(me) + 1);
            }
        }
        Map<String, Object> challenge = new LinkedHashMap<>();
        challenge.put("weekStart", week.toString());
        challenge.put("startsAt", start(week));
        challenge.put("endsAt", end(week));
        challenge.put("kind", kind.name());
        challenge.put("title", "Provocarea săptămânii");
        challenge.put("description", kind.description);
        challenge.put("unit", kind.unit);
        challenge.put("minContribution", kind.minContribution);
        challenge.put("reward", REWARD);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("challenge", challenge);
        res.put("guilds", guilds);
        if (mine != null) {
            res.put("mine", mine);
        }
        res.put("lastWeek", lastWeek(week.minusWeeks(1), me));
        return res;
    }

    private List<Map<String, Object>> top(Map<String, Long> contribution, String viewer) {
        List<String> ids = contribution.keySet().stream().limit(TOP_CONTRIBUTORS).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, Map<String, Object>> users = new HashMap<>();
        jdbc.query("SELECT id, name, avatar, public_profile FROM users WHERE id IN (%s)"
                .formatted(String.join(",", Collections.nCopies(ids.size(), "?"))), rs -> {
            Map<String, Object> u = new LinkedHashMap<>();
            String id = rs.getString("id");
            u.put("id", rs.getBoolean("public_profile") || id.equals(viewer) ? id : null);
            u.put("name", rs.getString("name"));
            u.put("avatar", AvatarCatalog.safe(rs.getString("avatar")));
            users.put(id, u);
        }, ids.toArray());
        List<Map<String, Object>> res = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> u = users.get(id);
            if (u == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>(u);
            m.put("rank", res.size() + 1);
            m.put("contribution", contribution.get(id));
            m.put("me", id.equals(viewer));
            res.add(m);
        }
        return res;
    }

    private Map<String, Object> lastWeek(LocalDate week, String viewer) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT guild_id, kind, target, final_progress, completed, rewarded_members FROM guild_challenges
                WHERE week_start = ? AND closed_at IS NOT NULL ORDER BY guild_id
                """, Date.valueOf(week));
        if (rows.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> guilds = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            GuildService.Guild g = GuildService.byId((String) r.get("guild_id"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("guild_id"));
            m.put("name", g == null ? r.get("guild_id") : g.name());
            m.put("icon", g == null ? "🛡️" : g.icon());
            m.put("goal", Kind.valueOf((String) r.get("kind")).title(((Number) r.get("target")).intValue()));
            m.put("progress", r.get("final_progress"));
            m.put("target", r.get("target"));
            m.put("completed", Boolean.TRUE.equals(r.get("completed")));
            m.put("rewardedMembers", r.get("rewarded_members"));
            guilds.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("weekStart", week.toString());
        res.put("guilds", guilds);
        if (viewer != null) {
            jdbc.query("SELECT guild_id, contribution, prize FROM guild_challenge_rewards WHERE week_start = ? AND user_id = ?",
                    rs -> {
                        res.put("myReward", Map.of("guildId", rs.getString("guild_id"),
                                "contribution", rs.getLong("contribution"), "prize", rs.getInt("prize")));
                    }, Date.valueOf(week), viewer);
        }
        return res;
    }
}
