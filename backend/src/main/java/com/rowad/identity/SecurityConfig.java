package com.rowad.identity;

import com.rowad.audit.UserActionAuditFilter;
import com.rowad.audit.UserActionAuditStore;
import com.rowad.shared.api.ApiSecurityErrors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.InvalidCsrfTokenException;
import org.springframework.security.web.csrf.MissingCsrfTokenException;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import tools.jackson.databind.ObjectMapper;

/** Session-only API authentication; unfinished business routes remain closed. */
@Configuration
public class SecurityConfig {
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        HttpSessionCsrfTokenRepository repository = new HttpSessionCsrfTokenRepository();
        repository.setHeaderName("X-CSRF-TOKEN");
        return repository;
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    CookieSerializer cookieSerializer() {
        DefaultCookieSerializer cookies = new DefaultCookieSerializer();
        cookies.setCookieName("SESSION");
        cookies.setUseSecureCookie(true);
        cookies.setUseHttpOnlyCookie(true);
        cookies.setSameSite("Lax");
        return cookies;
    }

    @Bean
    UserDetailsService noDefaultAccounts() {
        return username -> { throw new UsernameNotFoundException("Local session authentication only"); };
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
            SessionPolicy policy, CsrfTokenRepository csrfTokens,
            SecurityContextRepository contexts, SessionRevocationService revocations,
            UserActionAuditStore audit,
            @Value("${rowad.security.trusted-proxy-addresses:}") String trustedProxies) throws Exception {
        // Backup control has its own container-local secret and no browser
        // session. All /api/v1 POST/PUT/PATCH/DELETE requests keep CSRF.
        http.csrf(csrf -> csrf.csrfTokenRepository(csrfTokens)
                .ignoringRequestMatchers("/internal/maintenance/**"));
        http.securityContext(context -> context.securityContextRepository(contexts));
        http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED));
        http.formLogin(login -> login.disable());
        http.httpBasic(basic -> basic.disable());
        http.requestCache(cache -> cache.disable());
        http.addFilterBefore(new SessionPolicyFilter(policy, revocations, mapper), CsrfFilter.class);
        http.addFilterBefore(new UserActionAuditFilter(audit, mapper, trustedProxies),
                SessionPolicyFilter.class);
        http.authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/actuator/health/liveness", "/actuator/health/readiness")
                .permitAll()
                .requestMatchers("/internal/maintenance", "/internal/maintenance/**")
                .permitAll()
                .requestMatchers("/api/v1/auth/csrf", "/api/v1/auth/login")
                .permitAll()
                .requestMatchers("/api/v1/auth/logout", "/api/v1/auth/me",
                        "/api/v1/auth/change-password")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/dashboard")
                .authenticated()
                .requestMatchers("/api/v1/complaints", "/api/v1/complaints/*",
                        "/api/v1/complaints/*/files/*", "/api/v1/complaints/*/decision")
                .authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/dashboard/preferences")
                .authenticated()
                .requestMatchers("/api/v1/order-reviews", "/api/v1/order-reviews/*",
                        "/api/v1/order-reviews/*/decision")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/events")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/orders/*")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/orders/*/quotation/pdf")
                .authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/orders/*")
                .authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/orders/*")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/orders/*/invoice")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/orders/*/payment")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/orders/*/refund")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/uploads")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/uploads/capacity")
                .authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/uploads/*")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/reports/*")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/report-jobs")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/report-jobs/*",
                        "/api/v1/report-jobs/*/download")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/operations")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/audit")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/operations/backup",
                        "/api/v1/admin/operations/restore-verify",
                        "/api/v1/admin/operations/restore-live")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/system/notices")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/files/*/download",
                        "/api/v1/files/*/thumbnail")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/tasks/*")
                .authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/tasks")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/tasks")
                .authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/tasks/*")
                .authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/tasks/*")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/tasks/*/start")
                .authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/tasks/*/complete",
                        "/api/v1/tasks/*/fail")
                .authenticated()
                .requestMatchers("/api/v1/admin/users/*/reset-password")
                .authenticated()
                .requestMatchers("/api/v1/invoices/*/pdf", "/api/v1/receipts/*/pdf",
                        "/api/v1/invoices/*/render", "/api/v1/receipts/*/render",
                        "/api/v1/invoices/*/render-retry",
                        "/api/v1/receipts/*/render-retry")
                .authenticated()
                .requestMatchers("/api/v1/admin/users", "/api/v1/admin/users/*",
                        "/api/v1/admin/roles", "/api/v1/admin/roles/*",
                        "/api/v1/admin/permissions", "/api/v1/catalog/items",
                        "/api/v1/catalog/categories",
                        "/api/v1/orders/preview", "/api/v1/orders",
                        "/api/v1/admin/catalog/items", "/api/v1/admin/catalog/items/*",
                        "/api/v1/admin/company", "/api/v1/admin/brand-assets",
                        "/api/v1/admin/brand-assets/*")
                .authenticated()
                .anyRequest().denyAll());
        http.exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, exception) ->
                        ApiSecurityErrors.write(request, response, mapper,
                                HttpStatus.UNAUTHORIZED.value(), "UNAUTHENTICATED", "يرجى تسجيل الدخول."))
                .accessDeniedHandler((request, response, exception) -> {
                    boolean csrf = exception instanceof MissingCsrfTokenException
                            || exception instanceof InvalidCsrfTokenException;
                    ApiSecurityErrors.write(request, response, mapper,
                            HttpStatus.FORBIDDEN.value(), csrf ? "CSRF_INVALID" : "FORBIDDEN",
                            csrf ? "رمز الحماية غير صالح. حدّث الصفحة وحاول مرة أخرى."
                                    : "ليست لديك صلاحية لهذه العملية.");
                }));
        return http.build();
    }
}
