package gtshop.util;

import gtshop.web.ApiException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Reguli pentru parolele noi: lungime, varietate, parole frecvente, secvente evidente si
 * informatii din cont. Lista de parole frecvente este inclusa in aplicatie, fara servicii externe.
 */
public final class PasswordPolicy {
    public static final int MIN_LENGTH = 8;
    /** BCrypt foloseste doar primii 72 de octeti. */
    public static final int MAX_BYTES = 72;
    private static final int MIN_DISTINCT = 4;
    private static final int MIN_CONTEXT_LENGTH = 4;
    private static final Set<String> COMMON = load();

    private PasswordPolicy() {
    }

    public static void validate(String password, String email, String name) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw ApiException.badRequest("Parola trebuie să aibă cel puțin " + MIN_LENGTH + " caractere.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw ApiException.badRequest("Parola poate avea cel mult " + MAX_BYTES + " de caractere.");
        }
        if (password.isBlank() || password.chars().distinct().count() < MIN_DISTINCT || isSequence(password)) {
            throw ApiException.badRequest("Parola este prea simplă. Folosește o combinație mai variată de caractere.");
        }
        if (isCommon(password)) {
            throw ApiException.badRequest("WEAK_PASSWORD",
                    "Parola apare în listele de parole folosite frecvent. Alege o frază mai greu de ghicit.");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (contextTokens(email, name).stream().anyMatch(lower::contains)) {
            throw ApiException.badRequest("WEAK_PASSWORD", "Parola nu trebuie să conțină adresa de email sau numele tău.");
        }
    }

    static boolean isCommon(String password) {
        String lower = password.strip().toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) {
            return true;
        }
        String core = lower.replaceAll("^[^\\p{L}]+|[^\\p{L}]+$", "");
        return core.length() >= MIN_CONTEXT_LENGTH && COMMON.contains(core);
    }

    /** abcdefgh, 98765432 etc.: fiecare caracter difera de precedentul cu exact +1 sau exact -1. */
    static boolean isSequence(String password) {
        int step = password.charAt(1) - password.charAt(0);
        if (Math.abs(step) != 1) {
            return false;
        }
        for (int i = 2; i < password.length(); i++) {
            if (password.charAt(i) - password.charAt(i - 1) != step) {
                return false;
            }
        }
        return true;
    }

    /** Partea locala a emailului si numele, intregi si pe bucati de cel putin 4 caractere. */
    static Set<String> contextTokens(String email, String name) {
        Set<String> tokens = new HashSet<>();
        if (email != null) {
            int at = email.indexOf('@');
            addTokens(tokens, (at > 0 ? email.substring(0, at) : email).toLowerCase(Locale.ROOT), "[._+\\-]+");
        }
        if (name != null) {
            String lower = name.toLowerCase(Locale.ROOT);
            addTokens(tokens, lower, "[\\s.'\\-]+");
            String compact = lower.replaceAll("[\\s.'\\-]+", "");
            if (compact.length() >= MIN_CONTEXT_LENGTH) {
                tokens.add(compact);
            }
        }
        return tokens;
    }

    private static void addTokens(Set<String> tokens, String value, String separators) {
        if (value.strip().length() >= MIN_CONTEXT_LENGTH) {
            tokens.add(value.strip());
        }
        for (String part : value.split(separators)) {
            if (part.length() >= MIN_CONTEXT_LENGTH) {
                tokens.add(part);
            }
        }
    }

    private static Set<String> load() {
        Set<String> set = new HashSet<>();
        try (InputStream in = PasswordPolicy.class.getResourceAsStream("/security/common-passwords.txt")) {
            if (in == null) {
                throw new IllegalStateException("Lista de parole frecvente lipseste din aplicatie.");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String entry = line.strip().toLowerCase(Locale.ROOT);
                    if (!entry.isEmpty() && !entry.startsWith("#")) {
                        set.add(entry);
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Lista de parole frecvente nu poate fi citita.", e);
        }
        return Set.copyOf(set);
    }
}
