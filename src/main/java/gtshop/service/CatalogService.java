package gtshop.service;

import gtshop.model.FlashDeal;
import gtshop.model.Reward;
import gtshop.model.UserProfile;
import gtshop.repository.RewardRepository;
import gtshop.repository.UserRepository;
import gtshop.web.ApiException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Catalogul public de recompense: cautare (fara diacritice), filtre, sortari si oferta flash activa. */
@Service
public class CatalogService {
    public static final List<String> SORTS = List.of("featured", "price_asc", "price_desc", "new", "popular", "rating");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    static final int LOW_STOCK = 10;

    private final RewardRepository rewards;
    private final FlashDealService flashDeals;
    private final CatalogStats stats;
    private final TimeService time;
    private final UserRepository users;
    private final SkillTrackService skills;
    private final JdbcTemplate jdbc;

    public CatalogService(RewardRepository rewards, FlashDealService flashDeals, CatalogStats stats, TimeService time) {
        this(rewards, flashDeals, stats, time, null, null, null);
    }

    @Autowired
    public CatalogService(RewardRepository rewards, FlashDealService flashDeals, CatalogStats stats, TimeService time,
                          UserRepository users, SkillTrackService skills, JdbcTemplate jdbc) {
        this.rewards = rewards;
        this.flashDeals = flashDeals;
        this.stats = stats;
        this.time = time;
        this.users = users;
        this.skills = skills;
        this.jdbc = jdbc;
    }

    /** Datele agregate necesare pentru a construi vederile din catalog (o singura citire per cerere). */
    public record Snapshot(Map<String, FlashDeal> deals, Map<String, Long> sold, Map<String, CatalogStats.Rating> ratings,
                           Map<String, Long> wishlists) {
        public RewardView view(Reward r) {
            return CatalogService.view(r, deals.get(r.getId()), sold.getOrDefault(r.getId(), 0L),
                    ratings.get(r.getId()), wishlists.getOrDefault(r.getId(), 0L));
        }
    }

    @Transactional(readOnly = true)
    public Snapshot snapshot() {
        return new Snapshot(flashDeals.activeByReward(), soldLast30Days(), stats.ratings(), stats.wishlistCounts());
    }

    public record Deal(String id, int dealPrice, int discountPercent, java.time.Instant endsAt, int remaining, int perUserLimit) {}

    public record RewardView(String id, String name, String description, String fullDescription, int price, String image,
                             String category, boolean inStock, int stockCount, boolean lowStock, boolean isNew,
                             String fulfillment, int maxPerOrder, String minTier, Deal deal, long soldLast30Days,
                             Double rating, long reviewCount, long wishlistCount, int minXp, int minActivityDays) {}

    static String fold(String s) {
        if (s == null) {
            return "";
        }
        return DIACRITICS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
    }

    public Map<String, Object> list(String q, String category, String sort, boolean onlyInStock) {
        try {
            flashDeals.ensureDailyDeals();
        } catch (RuntimeException e) {
            // Ofertele zilei sunt un bonus: catalogul trebuie sa se incarce oricum
            org.slf4j.LoggerFactory.getLogger(CatalogService.class).warn("Ofertele zilei indisponibile: {}", e.getMessage());
        }
        return listInternal(q, category, sort, onlyInStock);
    }

    private Map<String, Object> listInternal(String q, String category, String sort, boolean onlyInStock) {
        String s = sort == null || sort.isBlank() ? "featured" : sort;
        if (!SORTS.contains(s)) {
            throw ApiException.badRequest("Sortare invalidă. Valori permise: " + String.join(", ", SORTS) + ".");
        }
        String query = q == null ? "" : fold(q.trim());
        if (query.length() > 60) {
            throw ApiException.badRequest("Termenul de căutare este prea lung.");
        }
        Snapshot snap = snapshot();
        List<RewardView> items = rewards.findActive().stream()
                .filter(r -> category == null || category.isBlank() || category.trim().equalsIgnoreCase(r.getCategory()))
                .filter(r -> !onlyInStock || r.getStockCount() > 0)
                .filter(r -> query.isEmpty() || fold(r.getName() + " " + r.getDescription() + " " + r.getFullDescription()
                        + " " + r.getCategory()).contains(query))
                .map(snap::view)
                .sorted(comparator(s))
                .toList();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rewards", items);
        res.put("total", items.size());
        res.put("categories", rewards.findActiveCategories());
        res.put("sorts", SORTS);
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(String id) {
        Reward r = rewards.findById(id).filter(Reward::isActive)
                .orElseThrow(() -> ApiException.notFound("Produsul nu a fost găsit."));
        Snapshot snap = snapshot();
        List<RewardView> related = rewards.findActive().stream()
                .filter(o -> !o.getId().equals(r.getId()) && o.getCategory() != null && o.getCategory().equals(r.getCategory()))
                .limit(4)
                .map(snap::view)
                .toList();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("reward", snap.view(r));
        res.put("related", related);
        return res;
    }

    public record CollectionView(String id, String title, String subtitle, String icon, List<String> rewardIds) {}

    public record RecommendationView(RewardView reward, String reason) {}

    /** Colecții tematice curate și recomandări explicate transparent după profilul tehnic și sold. */
    public Map<String, Object> collections(Optional<String> userId) {
        try {
            flashDeals.ensureDailyDeals();
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(CatalogService.class).warn("Ofertele zilei indisponibile: {}", e.getMessage());
        }
        return collectionsInternal(userId);
    }

    @Transactional(readOnly = true)
    protected Map<String, Object> collectionsInternal(Optional<String> userId) {
        Snapshot snap = snapshot();
        List<RewardView> active = rewards.findActive().stream()
                .map(snap::view)
                .sorted(comparator("featured"))
                .toList();

        List<String> starter = active.stream()
                .filter(r -> (r.deal() != null ? r.deal().dealPrice() : r.price()) <= 650)
                .map(RewardView::id).toList();
        List<String> career = active.stream()
                .filter(r -> Set.of("rew-templatecv", "rew-mentorat", "rew-meet").contains(r.id())
                        || "Premii exclusive".equalsIgnoreCase(r.category()))
                .map(RewardView::id).toList();
        List<String> learning = active.stream()
                .filter(r -> Set.of("rew-udemy", "rew-ghidgpt", "rew-alltracks", "rew-mentorat").contains(r.id())
                        || ("Premii digitale".equalsIgnoreCase(r.category()) && !Reward.FULFILLMENT_BADGE.equals(r.fulfillment())))
                .map(RewardView::id).toList();
        List<String> physical = active.stream()
                .filter(r -> Reward.FULFILLMENT_PHYSICAL.equals(r.fulfillment()))
                .map(RewardView::id).toList();

        List<CollectionView> collections = List.of(
                new CollectionView("starter-pack", "Start Rapid", "Premii accesibile după primele zile de streak și quiz-uri.", "🚀", starter),
                new CollectionView("career-boost", "Carieră & Mentorat", "Pregătire pentru interviuri, feedback 1:1 și networking GT.", "🎯", career),
                new CollectionView("deep-learning", "Învățare Accelerată", "Cursuri, ghiduri aplicate și acces extins la track-uri.", "🧠", learning),
                new CollectionView("desk-gear", "Setup & Gear Fizic", "Obiecte Generația Tech și periferice livrate prin curier.", "📦", physical));

        List<RecommendationView> recommended = userId.map(uid -> recommendForUser(uid, active)).orElse(List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("collections", collections);
        out.put("recommended", recommended);
        return out;
    }

    private List<RecommendationView> recommendForUser(String userId, List<RewardView> active) {
        if (users == null) return List.of();
        UserProfile u = users.findById(userId).orElse(null);
        if (u == null) return List.of();

        Set<String> bought = new HashSet<>();
        if (jdbc != null) {
            bought.addAll(jdbc.queryForList("""
                    SELECT DISTINCT p.reward_id FROM purchase_records p JOIN orders o ON o.id = p.order_id
                    WHERE p.user_id = ? AND o.status <> 'CANCELLED' AND p.reward_id IS NOT NULL
                    """, String.class, userId));
        }
        String dominantTrack = null;
        if (skills != null) {
            Object dom = skills.publicSummary(userId).get("dominantTrackId");
            if (dom instanceof String s) dominantTrack = s;
        }
        if (dominantTrack == null) {
            dominantTrack = switch (u.getGuildId() == null ? "JAVA_KNIGHTS" : u.getGuildId()) {
                case "FRONTEND_NINJAS" -> "WEB_FRONTEND";
                case "PYTHON_WIZARDS" -> "PYTHON_DATA";
                case "DEVOPS_TITANS" -> "DEVOPS_CLOUD";
                default -> "JAVA_BACKEND";
            };
        }

        String trackLabel = switch (dominantTrack) {
            case "WEB_FRONTEND" -> "Frontend Modern & Web";
            case "PYTHON_DATA" -> "Python & AI Aplicat";
            case "DEVOPS_CLOUD" -> "DevOps & Cloud";
            default -> "Java & Backend";
        };
        Set<String> trackPreferred = switch (dominantTrack) {
            case "PYTHON_DATA" -> Set.of("rew-ghidgpt", "rew-udemy", "rew-mentorat", "rew-alltracks");
            case "WEB_FRONTEND" -> Set.of("rew-udemy", "rew-templatecv", "rew-mouse", "rew-tricou");
            case "DEVOPS_CLOUD" -> Set.of("rew-alltracks", "rew-udemy", "rew-mentorat", "rew-agenda");
            default -> Set.of("rew-mentorat", "rew-udemy", "rew-templatecv", "rew-alltracks");
        };

        List<RecommendationView> picks = new ArrayList<>();
        Set<String> added = new HashSet<>();
        int balance = u.getActivityPoints();

        for (RewardView r : active) {
            if (!r.inStock() || (Reward.FULFILLMENT_BADGE.equals(r.fulfillment()) && bought.contains(r.id()))) continue;
            if (r.deal() != null && added.add(r.id())) {
                picks.add(new RecommendationView(r, "În ofertă flash acum (−" + r.deal().discountPercent() + "%)"));
                if (picks.size() >= 4) return picks;
            }
        }
        for (RewardView r : active) {
            if (!r.inStock() || added.contains(r.id()) || (Reward.FULFILLMENT_BADGE.equals(r.fulfillment()) && bought.contains(r.id()))) continue;
            if (trackPreferred.contains(r.id()) && added.add(r.id())) {
                picks.add(new RecommendationView(r, "Recomandat pentru direcția ta: " + trackLabel));
                if (picks.size() >= 4) return picks;
            }
        }
        for (RewardView r : active) {
            int effective = r.deal() != null ? r.deal().dealPrice() : r.price();
            if (!r.inStock() || added.contains(r.id()) || (Reward.FULFILLMENT_BADGE.equals(r.fulfillment()) && bought.contains(r.id()))) continue;
            if (effective <= balance && added.add(r.id())) {
                picks.add(new RecommendationView(r, "Îl poți revendica imediat cu soldul tău actual"));
                if (picks.size() >= 4) return picks;
            }
        }
        for (RewardView r : active) {
            if (r.inStock() && added.add(r.id())) {
                picks.add(new RecommendationView(r, "Apreciat în comunitatea Generația Tech"));
                if (picks.size() >= 4) return picks;
            }
        }
        return picks;
    }

    private Map<String, Long> soldLast30Days() {
        Map<String, Long> m = new HashMap<>();
        for (Object[] row : rewards.unitsSoldSince(time.now().minus(Duration.ofDays(30)))) {
            m.put((String) row[0], ((Number) row[1]).longValue());
        }
        return m;
    }

    private static Comparator<RewardView> comparator(String sort) {
        return switch (sort) {
            case "price_asc" -> Comparator.comparingInt(RewardView::price).thenComparing(RewardView::id);
            case "price_desc" -> Comparator.comparingInt(RewardView::price).reversed().thenComparing(RewardView::id);
            case "new" -> Comparator.comparing(RewardView::isNew).reversed().thenComparing(RewardView::id);
            case "popular" -> Comparator.comparingLong(RewardView::soldLast30Days).reversed().thenComparing(RewardView::id);
            case "rating" -> Comparator.comparingDouble((RewardView v) -> v.rating() == null ? -1 : v.rating()).reversed()
                    .thenComparing(Comparator.comparingLong(RewardView::reviewCount).reversed())
                    .thenComparing(RewardView::id);
            default -> Comparator.comparing((RewardView v) -> v.deal() == null)
                    .thenComparing(v -> v.category() == null ? "" : v.category())
                    .thenComparingInt(RewardView::price);
        };
    }

    static RewardView view(Reward r, FlashDeal d, long sold, CatalogStats.Rating rating, long wishlists) {
        Deal deal = null;
        if (d != null && r.getStockCount() > 0) {
            deal = new Deal(d.getId(), d.dealPrice(r.getPrice()), d.getDiscountPercent(), d.getEndsAt(),
                    Math.min(d.remaining(), r.getStockCount()), d.getPerUserLimit());
        }
        return new RewardView(r.getId(), r.getName(), r.getDescription(), r.getFullDescription(), r.getPrice(),
                r.getImage(), r.getCategory(), r.getStockCount() > 0, r.getStockCount(),
                r.getStockCount() > 0 && r.getStockCount() <= LOW_STOCK, r.isNew(), r.getFulfillment(),
                r.getMaxPerOrder(), r.getMinTier(), deal, sold, rating == null ? null : rating.average(),
                rating == null ? 0 : rating.count(), wishlists, r.getMinXp(), r.getMinActivityDays());
    }
}
