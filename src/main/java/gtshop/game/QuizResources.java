package gtshop.game;

import java.util.List;
import java.util.Map;

/**
 * Resurse oficiale de studiu recomandate in Caietul de Quiz, grupate pe categorie.
 * Toate URL-urile sunt HTTPS catre documentatii de referinta verificate.
 */
public final class QuizResources {
    public record Resource(String title, String source, String url) {}

    private static final List<Resource> DEFAULT = List.of(
            new Resource("MDN Web Docs — Referință pentru dezvoltatori", "Mozilla", "https://developer.mozilla.org/en-US/"),
            new Resource("OWASP Cheat Sheet Series — Practici de securitate", "OWASP", "https://cheatsheetseries.owasp.org/"));

    private static final Map<String, List<Resource>> BY_CATEGORY = Map.ofEntries(
            Map.entry("Accesibilitate", List.of(
                    new Resource("WAI-ARIA Authoring Practices Guide (APG)", "W3C WAI", "https://www.w3.org/WAI/ARIA/apg/"),
                    new Resource("Accessibility Guide & Contrast WCAG", "MDN", "https://developer.mozilla.org/en-US/docs/Web/Accessibility"))),
            Map.entry("Algoritmi", List.of(
                    new Resource("TimeComplexity & structuri standard", "Python Wiki", "https://wiki.python.org/moin/TimeComplexity"),
                    new Resource("Collections Framework Algorithms", "Oracle Java Docs", "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collections.html"))),
            Map.entry("Baze de date", List.of(
                    new Resource("Concurrency Control, MVCC & Explicit Locking", "PostgreSQL 18 Docs", "https://www.postgresql.org/docs/18/mvcc.html"),
                    new Resource("Indexes and Query Performance", "PostgreSQL 18 Docs", "https://www.postgresql.org/docs/18/indexes.html"))),
            Map.entry("CSS", List.of(
                    new Resource("CSS Grid & Flexbox Layout Guide", "MDN", "https://developer.mozilla.org/en-US/docs/Web/CSS/CSS_grid_layout"),
                    new Resource("CSS Custom Properties (Variables)", "MDN", "https://developer.mozilla.org/en-US/docs/Web/CSS/Using_CSS_custom_properties"))),
            Map.entry("Cloud", List.of(
                    new Resource("The Twelve-Factor App Methodology", "12factor.net", "https://12factor.net/"),
                    new Resource("Cloudflare Zero Trust & Origin Protection", "Cloudflare Docs", "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/"))),
            Map.entry("DevOps", List.of(
                    new Resource("Container Security & Non-Root Best Practices", "Docker Docs", "https://docs.docker.com/build/building/best-practices/"),
                    new Resource("systemd.exec — Sandboxing & Service Hardening", "freedesktop.org", "https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html"))),
            Map.entry("Git", List.of(
                    new Resource("Pro Git Book — Branching, Merging & History", "git-scm.com", "https://git-scm.com/book/en/v2"),
                    new Resource("Git Reference Manual", "git-scm.com", "https://git-scm.com/docs"))),
            Map.entry("HTML", List.of(
                    new Resource("HTML Elements & Semantic Document Structure", "MDN", "https://developer.mozilla.org/en-US/docs/Web/HTML/Element"),
                    new Resource("HTML Living Standard — Dialog & Forms", "WHATWG", "https://html.spec.whatwg.org/multipage/interactive-elements.html#the-dialog-element"))),
            Map.entry("HTTP", List.of(
                    new Resource("HTTP Semantics (RFC 9110) — Methods, Status & Caching", "MDN", "https://developer.mozilla.org/en-US/docs/Web/HTTP/Methods"),
                    new Resource("HTTP Security Headers & Cookies", "MDN", "https://developer.mozilla.org/en-US/docs/Web/HTTP/Cookies"))),
            Map.entry("Java", List.of(
                    new Resource("Java SE 21 Language Updates (Records, Pattern Matching, Virtual Threads)", "Oracle Docs", "https://docs.oracle.com/en/java/javase/21/language/java-language-changes.html"),
                    new Resource("java.util.concurrent — Thread Safety & Immutability", "Oracle Docs", "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html"))),
            Map.entry("JavaScript", List.of(
                    new Resource("JavaScript Modules, Promises & AbortController", "MDN", "https://developer.mozilla.org/en-US/docs/Web/JavaScript/Guide/Modules"),
                    new Resource("Event Loop, Microtasks & Concurrency Model", "MDN", "https://developer.mozilla.org/en-US/docs/Web/JavaScript/Event_loop"))),
            Map.entry("Linux", List.of(
                    new Resource("Linux Manual Pages — Processes, Permissions & Signals", "man7.org", "https://man7.org/linux/man-pages/index.html"),
                    new Resource("systemd Service & Timer Units", "freedesktop.org", "https://www.freedesktop.org/software/systemd/man/latest/systemd.service.html"))),
            Map.entry("Python", List.of(
                    new Resource("The Python Standard Library & Data Model", "Python Docs", "https://docs.python.org/3/library/index.html"),
                    new Resource("Common Gotchas — Mutable Default Arguments & Scoping", "Python Guide", "https://docs.python-guide.org/writing/gotchas/"))),
            Map.entry("Rețele", List.of(
                    new Resource("Transport Layer Security (TLS 1.3) & DNS Overview", "Cloudflare Learning", "https://www.cloudflare.com/learning/ssl/transport-layer-security-tls/"),
                    new Resource("TCP/IP, Reverse Proxies & Keep-Alive", "NGINX Docs", "https://nginx.org/en/docs/http/ngx_http_proxy_module.html"))),
            Map.entry("SQL", List.of(
                    new Resource("SQL Queries, Joins, Window Functions & Aggregations", "PostgreSQL 18 Docs", "https://www.postgresql.org/docs/18/queries.html"),
                    new Resource("SQL Injection Prevention Cheat Sheet", "OWASP", "https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html"))),
            Map.entry("Securitate", List.of(
                    new Resource("OWASP Top 10 & Cheat Sheet Series (XSS, CSRF, Session, MFA)", "OWASP", "https://cheatsheetseries.owasp.org/index.html"),
                    new Resource("Content Security Policy (CSP) & Cross-Origin Isolation", "MDN", "https://developer.mozilla.org/en-US/docs/Web/HTTP/CSP"))),
            Map.entry("Spring", List.of(
                    new Resource("Spring Boot Reference Documentation", "Spring Docs", "https://docs.spring.io/spring-boot/index.html"),
                    new Resource("Spring Security Architecture & Transaction Management", "Spring Docs", "https://docs.spring.io/spring-security/reference/index.html"))),
            Map.entry("Structuri de date", List.of(
                    new Resource("Java Collections Framework Overview", "Oracle Docs", "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/doc-files/coll-overview.html"),
                    new Resource("Python collections — High-performance container datatypes", "Python Docs", "https://docs.python.org/3/library/collections.html"))),
            Map.entry("Testare", List.of(
                    new Resource("JUnit 5 User Guide", "junit.org", "https://junit.org/junit5/docs/current/user-guide/"),
                    new Resource("Playwright End-to-End Testing Best Practices", "Playwright Docs", "https://playwright.dev/docs/best-practices"))),
            Map.entry("Web", List.of(
                    new Resource("Web Platform APIs, Service Workers & PWA", "MDN", "https://developer.mozilla.org/en-US/docs/Web/Progressive_web_apps"),
                    new Resource("Web.dev — Core Web Vitals & Performance", "Google web.dev", "https://web.dev/explore/learn-core-web-vitals"))));

    private QuizResources() {}

    public static List<Resource> forCategory(String category) {
        if (category == null || category.isBlank()) return DEFAULT;
        return BY_CATEGORY.getOrDefault(category.trim(), DEFAULT);
    }
}
