package gtshop.security;

import tools.jackson.databind.ObjectMapper;
import gtshop.config.AppProperties;
import gtshop.web.GlobalExceptionHandler;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Model de acces: totul este privat implicit. Doar citirea catalogului, a clasamentelor si
 * a feed-ului public este permisa anonim. Nu mai exista utilizator implicit.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final AppProperties props;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter, AppProperties props, ObjectMapper objectMapper) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SessionCookies cookies) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            // Cookie-urile cer CSRF inclusiv la login. Clienții Bearer nu primesc identitate din cookie.
            .csrf(csrf -> csrf.csrfTokenRepository(cookies.csrfRepository())
                .sessionAuthenticationStrategy(new org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy())
                .requireCsrfProtectionMatcher(cookies::needsCsrf))
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            // Autentificarea se reconstruiește la fiecare cerere; rotația CSRF are loc doar la emitere/logout.
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .headers(h -> h
                .frameOptions(f -> f.deny())
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .contentSecurityPolicy(c -> c.policyDirectives("default-src 'none'; frame-ancestors 'none'")))
            .authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/auth/session", "/api/auth/csrf").permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/api-docs/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/auth/mfa/verify",
                        "/api/auth/email/request", "/api/auth/email/verify", "/api/auth/password/forgot", "/api/auth/password/reset",
                        "/api/vouchers/verify").permitAll()
                .requestMatchers(HttpMethod.GET,
                        "/api/rewards", "/api/rewards/**",
                        "/api/flash-deals",
                        "/api/leaderboard", "/api/leaderboard/**",
                        "/api/gamification/leaderboard",
                        "/api/gamification/quiz",
                        "/api/gamification/sprint",
                        "/api/games/wordle",
                        "/api/gamification/config",
                        "/api/guilds", "/api/guilds/challenges",
                        "/api/community/**",
                        "/api/users/*",
                        "/api/proposals", "/api/proposals/categories", "/api/proposals/roadmap",
                        "/api/skills", "/api/skills/modules/*", "/api/skills/labs/*", "/api/skills/bug-hunter",
                        "/api/duels",
                        "/api/meta/**").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated())
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> writeJson(res, HttpServletResponse.SC_UNAUTHORIZED,
                        "UNAUTHORIZED", "Trebuie să fii autentificat."))
                .accessDeniedHandler((req, res, ex) -> {
                    if (ex instanceof org.springframework.security.web.csrf.CsrfException) {
                        writeJson(res, HttpServletResponse.SC_FORBIDDEN, "CSRF_INVALID", "Verificarea cererii a expirat. Reîncarcă pagina înainte de a repeta acțiunea.");
                    } else if (pendingAdminMfa()) {
                        writeJson(res, HttpServletResponse.SC_FORBIDDEN, "ADMIN_MFA_REQUIRED",
                                "Administrarea cere autentificarea în doi pași. Activeaz-o din profil sau reconectează-te cu codul din aplicație.");
                    } else {
                        writeJson(res, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "Nu ai acces la această resursă.");
                    }
                }))
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    private static boolean pendingAdminMfa() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AuthUser user && user.isAdmin() && !user.mfa();
    }

    private void writeJson(HttpServletResponse res, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(res.getOutputStream(), GlobalExceptionHandler.body(code, message));
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(props.getCorsOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key", "X-Session-Transport", "X-Session-ID", "X-XSRF-TOKEN"));
        configuration.setAllowCredentials(false);
        configuration.setExposedHeaders(List.of(gtshop.service.SessionService.EXPIRY_HEADER));
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(11);
    }
}
