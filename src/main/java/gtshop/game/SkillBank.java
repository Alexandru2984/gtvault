package gtshop.game;

import gtshop.config.AppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Banca de trasee tehnice (Arborele de Skilluri) și provocări zilnice Code Bug Hunter.
 * Variantele sunt amestecate determinist per utilizator, iar amprenta SHA-256 acoperă exclusiv
 * conținutul vizibil în formular.
 */
@Component
public class SkillBank {
    private static final Logger log = LoggerFactory.getLogger(SkillBank.class);

    public record SkillQuestion(String id, String question, List<String> options, int answer, String explanation) {}

    public record SkillModule(String id, int tier, String tierLabel, String title, String summary, List<String> topics,
                              int rewardPoints, int passScore, List<String> takeaways, List<SkillQuestion> questions) {}

    public record SkillTrack(String id, String title, String subtitle, String icon, String color, String guildId,
                             int trackBonus, List<SkillModule> modules) {}

    public record BugChallenge(String id, String trackId, String language, String severity, String title,
                               String context, List<String> lines, int buggyLine, List<String> fixes,
                               int correctFix, String explanation) {}

    public record ArchLabOption(String label, String tradeoff) {}

    public record ArchLab(String id, String trackId, String title, String scenario, List<String> constraints,
                          int rewardPoints, int optimalIndex, List<ArchLabOption> options) {}

    public record PreparedQuestion(String id, String question, List<String> options, int correctIndex, String explanation) {}

    public record PreparedModule(SkillTrack track, SkillModule module, List<PreparedQuestion> questions, String version) {}

    public record PreparedBug(BugChallenge source, List<String> fixes, int correctFix, String version) {}

    public record PreparedArchLab(ArchLab source, SkillTrack track, List<ArchLabOption> options, int optimalIndex, String version) {}

    private final List<SkillTrack> tracks;
    private final Map<String, SkillTrack> tracksById;
    private final Map<String, SkillTrack> trackByModuleId;
    private final Map<String, SkillModule> modulesById;
    private final Map<String, SkillQuestion> questionsById;
    private final Map<String, String> trackIdByQuestionId;
    private final List<BugChallenge> bugs;
    private final List<ArchLab> labs;
    private final Map<String, ArchLab> labsById;

    public SkillBank(ObjectMapper mapper) throws IOException {
        this(mapper, "");
    }

    @Autowired
    public SkillBank(ObjectMapper mapper, AppProperties props) throws IOException {
        this(mapper, props.getContentDir());
    }

    private SkillBank(ObjectMapper mapper, String contentDir) throws IOException {
        this.tracks = List.copyOf(read(mapper, contentDir, "skills.json", new TypeReference<List<SkillTrack>>() {}));
        this.bugs = List.copyOf(read(mapper, contentDir, "bughunter.json", new TypeReference<List<BugChallenge>>() {}));
        this.labs = List.copyOf(read(mapper, contentDir, "archlabs.json", new TypeReference<List<ArchLab>>() {}));
        Map<String, SkillTrack> tMap = new LinkedHashMap<>();
        Map<String, SkillTrack> tmMap = new LinkedHashMap<>();
        Map<String, SkillModule> mMap = new LinkedHashMap<>();
        Map<String, SkillQuestion> qMap = new LinkedHashMap<>();
        Map<String, String> tqMap = new LinkedHashMap<>();
        Map<String, ArchLab> lMap = new LinkedHashMap<>();
        validateAndIndex(tMap, tmMap, mMap, qMap, tqMap, lMap);
        this.tracksById = Map.copyOf(tMap);
        this.trackByModuleId = Map.copyOf(tmMap);
        this.modulesById = Map.copyOf(mMap);
        this.questionsById = Map.copyOf(qMap);
        this.trackIdByQuestionId = Map.copyOf(tqMap);
        this.labsById = Map.copyOf(lMap);
    }

    private static <T> T read(ObjectMapper mapper, String contentDir, String name, TypeReference<T> type) throws IOException {
        if (contentDir != null && !contentDir.isBlank()) {
            Path external = Path.of(contentDir, name);
            if (Files.isRegularFile(external)) {
                log.info("Continut skilluri incarcat din {}", external);
                return mapper.readValue(Files.readString(external, StandardCharsets.UTF_8), type);
            }
        }
        try (InputStream in = new ClassPathResource("content/" + name).getInputStream()) {
            return mapper.readValue(new String(in.readAllBytes(), StandardCharsets.UTF_8), type);
        }
    }

    private void validateAndIndex(Map<String, SkillTrack> tMap, Map<String, SkillTrack> tmMap, Map<String, SkillModule> mMap,
                                  Map<String, SkillQuestion> qMap, Map<String, String> tqMap, Map<String, ArchLab> lMap) {
        if (tracks.isEmpty() || bugs.isEmpty() || labs.isEmpty()) {
            throw new IllegalStateException("Continutul pentru trasee de skilluri, arhitectura sau Bug Hunter lipseste.");
        }
        var qIds = new HashSet<String>();
        for (SkillTrack t : tracks) {
            if (t.id() == null || t.id().isBlank() || tMap.put(t.id(), t) != null || t.modules() == null || t.modules().isEmpty()) {
                throw new IllegalStateException("Traseu invalid in skills.json: " + t.id());
            }
            int expectedTier = 1;
            for (SkillModule m : t.modules()) {
                if (m.id() == null || m.id().isBlank() || mMap.put(m.id(), m) != null || m.tier() != expectedTier++
                        || m.rewardPoints() <= 0 || m.questions() == null || m.questions().size() < 2
                        || m.passScore() < 1 || m.passScore() > m.questions().size()
                        || m.takeaways() == null || m.takeaways().isEmpty()) {
                    throw new IllegalStateException("Modul invalid in skills.json: " + m.id());
                }
                tmMap.put(m.id(), t);
                for (SkillQuestion q : m.questions()) {
                    if (q.id() == null || q.id().isBlank() || !qIds.add(q.id())
                            || q.question() == null || q.question().isBlank()
                            || q.explanation() == null || q.explanation().isBlank()
                            || q.options() == null || q.options().size() < 2 || q.options().size() > 6
                            || q.answer() < 0 || q.answer() >= q.options().size()) {
                        throw new IllegalStateException("Intrebare invalida in skills.json: " + q.id());
                    }
                    qMap.put(q.id(), q);
                    tqMap.put(q.id(), t.id());
                }
            }
        }
        var bugIds = new HashSet<String>();
        for (BugChallenge b : bugs) {
            if (b.id() == null || b.id().isBlank() || !bugIds.add(b.id()) || !tMap.containsKey(b.trackId())
                    || b.lines() == null || b.lines().size() < 3 || b.lines().size() > 20
                    || b.buggyLine() < 1 || b.buggyLine() > b.lines().size()
                    || b.fixes() == null || b.fixes().size() < 2 || b.fixes().size() > 6
                    || b.correctFix() < 0 || b.correctFix() >= b.fixes().size()
                    || b.explanation() == null || b.explanation().isBlank()) {
                throw new IllegalStateException("Provocare invalida in bughunter.json: " + b.id());
            }
        }
        for (ArchLab l : labs) {
            if (l.id() == null || l.id().isBlank() || lMap.put(l.id(), l) != null || !tMap.containsKey(l.trackId())
                    || l.title() == null || l.title().isBlank() || l.scenario() == null || l.scenario().isBlank()
                    || l.rewardPoints() <= 0 || l.options() == null || l.options().size() < 3 || l.options().size() > 6
                    || l.optimalIndex() < 0 || l.optimalIndex() >= l.options().size()) {
                throw new IllegalStateException("Scenariu invalid in archlabs.json: " + l.id());
            }
        }
    }

    public List<SkillTrack> tracks() { return tracks; }
    public SkillTrack track(String id) { return tracksById.get(id); }
    public int totalModules() { return modulesById.size(); }
    public List<ArchLab> labs() { return labs; }
    public ArchLab lab(String id) { return labsById.get(id); }

    public PreparedArchLab prepareLab(String labId, String seedKey) {
        ArchLab lab = labsById.get(labId);
        if (lab == null) return null;
        SkillTrack track = tracksById.get(lab.trackId());
        List<Integer> order = new ArrayList<>(lab.options().size());
        for (int i = 0; i < lab.options().size(); i++) order.add(i);
        Collections.shuffle(order, new Random(ContentBank.stableHash("archlab|" + seedKey + "|" + lab.id())));
        List<ArchLabOption> shuffled = new ArrayList<>(order.size());
        int optimal = -1;
        List<String> fields = new ArrayList<>(List.of(lab.id(), lab.title(), lab.scenario()));
        for (int i = 0; i < order.size(); i++) {
            ArchLabOption opt = lab.options().get(order.get(i));
            shuffled.add(opt);
            fields.add(opt.label());
            if (order.get(i) == lab.optimalIndex()) optimal = i;
        }
        return new PreparedArchLab(lab, track, List.copyOf(shuffled), optimal, sha256(fields));
    }

    public List<String> pickDuelQuestionIds(String trackId, int count, String seedKey) {
        List<String> pool = new ArrayList<>();
        for (var entry : trackIdByQuestionId.entrySet()) {
            if ("MIXED".equals(trackId) || entry.getValue().equals(trackId)) {
                pool.add(entry.getKey());
            }
        }
        if (pool.isEmpty()) return List.of();
        Collections.shuffle(pool, new Random(ContentBank.stableHash("duel-pick|" + seedKey + "|" + trackId)));
        return List.copyOf(pool.subList(0, Math.min(count, pool.size())));
    }

    public PreparedQuestion prepareDuelQuestion(String questionId, String duelId) {
        SkillQuestion q = questionsById.get(questionId);
        if (q == null) return null;
        List<Integer> order = new ArrayList<>(q.options().size());
        for (int i = 0; i < q.options().size(); i++) order.add(i);
        Collections.shuffle(order, new Random(ContentBank.stableHash("duel-q|" + duelId + "|" + q.id())));
        List<String> opts = new ArrayList<>(order.size());
        int correct = -1;
        for (int i = 0; i < order.size(); i++) {
            opts.add(q.options().get(order.get(i)).trim());
            if (order.get(i) == q.answer()) correct = i;
        }
        return new PreparedQuestion(q.id(), q.question(), List.copyOf(opts), correct, q.explanation());
    }

    public PreparedModule prepareModule(String moduleId, String seedKey) {
        SkillModule mod = modulesById.get(moduleId);
        if (mod == null) return null;
        SkillTrack track = trackByModuleId.get(moduleId);
        List<PreparedQuestion> prepared = new ArrayList<>(mod.questions().size());
        List<String> fingerprint = new ArrayList<>();
        fingerprint.add(mod.id());
        fingerprint.add(mod.title());
        for (SkillQuestion q : mod.questions()) {
            List<Integer> order = new ArrayList<>(q.options().size());
            for (int i = 0; i < q.options().size(); i++) order.add(i);
            Collections.shuffle(order, new Random(ContentBank.stableHash("skill|" + seedKey + "|" + mod.id() + "|" + q.id())));
            List<String> opts = new ArrayList<>(order.size());
            int correct = -1;
            for (int i = 0; i < order.size(); i++) {
                String text = q.options().get(order.get(i)).trim();
                opts.add(text);
                if (order.get(i) == q.answer()) correct = i;
            }
            prepared.add(new PreparedQuestion(q.id(), q.question(), List.copyOf(opts), correct, q.explanation()));
            fingerprint.add(q.id());
            fingerprint.add(q.question());
            fingerprint.addAll(opts);
        }
        return new PreparedModule(track, mod, List.copyOf(prepared), sha256(fingerprint));
    }

    public PreparedBug bugFor(String seedKey, LocalDate day) {
        int offset = Math.floorMod(ContentBank.stableHash("bug-offset|" + seedKey), bugs.size());
        BugChallenge b = bugs.get(Math.floorMod(day.toEpochDay() + offset, bugs.size()));
        return prepareBug(b, seedKey, day);
    }

    public PreparedBug bugById(String id, String seedKey, LocalDate day) {
        for (BugChallenge b : bugs) {
            if (b.id().equals(id)) return prepareBug(b, seedKey, day);
        }
        return null;
    }

    private static PreparedBug prepareBug(BugChallenge b, String seedKey, LocalDate day) {
        List<Integer> order = new ArrayList<>(b.fixes().size());
        for (int i = 0; i < b.fixes().size(); i++) order.add(i);
        Collections.shuffle(order, new Random(ContentBank.stableHash("bug-fix|" + seedKey + "|" + day + "|" + b.id())));
        List<String> shuffled = new ArrayList<>(order.size());
        int correct = -1;
        for (int i = 0; i < order.size(); i++) {
            shuffled.add(b.fixes().get(order.get(i)).trim());
            if (order.get(i) == b.correctFix()) correct = i;
        }
        List<String> fields = new ArrayList<>(List.of(b.id(), b.title(), b.language()));
        fields.addAll(b.lines());
        fields.addAll(shuffled);
        return new PreparedBug(b, List.copyOf(shuffled), correct, sha256(fields));
    }

    private static String sha256(List<String> fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
