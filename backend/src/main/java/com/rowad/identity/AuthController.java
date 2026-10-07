package com.rowad.identity;

import com.rowad.audit.UserActionAuditFilter;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.operations.MaintenanceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Session-only browser authentication. No token or password is returned to the client. */
@RestController
@RequestMapping("/api/v1/auth")
public final class AuthController {
    private final AuthenticationService identities;
    private final InitialCredentialService credentials;
    private final AuthorizationPolicy authorization;
    private final SessionPolicy sessions;
    private final SecurityContextRepository contexts;
    private final CsrfTokenRepository csrfTokens;
    private final PasswordService passwords;
    private final LoginThrottle throttle;
    private final MaintenanceService maintenance;

    public AuthController(AuthenticationService identities, InitialCredentialService credentials,
            AuthorizationPolicy authorization, SessionPolicy sessions,
            SecurityContextRepository contexts, CsrfTokenRepository csrfTokens,
            PasswordService passwords, LoginThrottle throttle, MaintenanceService maintenance) {
        this.identities = identities;
        this.credentials = credentials;
        this.authorization = authorization;
        this.sessions = sessions;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
        this.passwords = passwords;
        this.throttle = throttle;
        this.maintenance = maintenance;
    }

    public record LoginRequest(String username, String password) {}
    public record ChangePasswordRequest(String currentPassword, String newPassword) {}
    public record CsrfResponse(String headerName, String token) {}
    public record MeResponse(UUID id, String username, String displayName,
            boolean mustChangePassword, boolean protectedManager, List<String> permissions,
            boolean maintenanceActive) {}

    @GetMapping("/csrf")
    public ResponseEntity<CsrfResponse> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new CsrfResponse(token.getHeaderName(), token.getToken()));
    }

    @PostMapping("/login")
    public ResponseEntity<MeResponse> login(@RequestBody LoginRequest body,
            HttpServletRequest request, HttpServletResponse response) {
        String submittedUsername = body == null ? null : body.username();
        if (submittedUsername != null) {
            request.setAttribute(UserActionAuditFilter.LOGIN_NAME_ATTRIBUTE, submittedUsername);
        }
        throttle.check(submittedUsername, request);
        char[] password = body == null || body.password() == null
                ? new char[0] : body.password().toCharArray();
        AuthenticationService.Identity identity;
        try {
            identity = identities.authenticate(submittedUsername, password);
        } catch (BadCredentialsException failure) {
            throttle.failure(submittedUsername, request);
            throw failure;
        } finally {
            Arrays.fill(password, '\0');
        }
        throttle.success(submittedUsername);
        HttpSession session = request.getSession(true);
        request.changeSessionId();
        sessions.begin(session);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new SessionActor(identity.id(), identity.authVersion()), null, List.of()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        csrfTokens.saveToken(null, request, response); // refresh after authentication
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(identity));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/me")
    public ResponseEntity<MeResponse> me(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(view(identities.current(actor(request))));
    }

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(@RequestBody ChangePasswordRequest body,
            HttpServletRequest request) {
        SessionActor actor = actor(request);
        identities.current(actor);
        char[] current = body == null || body.currentPassword() == null
                ? new char[0] : body.currentPassword().toCharArray();
        char[] replacement = body == null || body.newPassword() == null
                ? new char[0] : body.newPassword().toCharArray();
        try {
            try { passwords.validate(replacement); }
            catch (IllegalArgumentException invalid) {
                throw ApiInputException.invalid("PASSWORD_INVALID",
                        "كلمة المرور الجديدة يجب أن تتكون من ٨ إلى ١٢٨ حرفاً وتحتوي حرفاً صغيراً وحرفاً كبيراً ورقماً. الرموز اختيارية.");
            }
            credentials.changeCredential(actor.userId(), current, replacement);
        } catch (IllegalArgumentException failure) {
            throw new BadCredentialsException(AuthenticationService.BAD_CREDENTIALS);
        } finally {
            Arrays.fill(current, '\0');
            Arrays.fill(replacement, '\0');
        }
        HttpSession session = request.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private SessionActor actor(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof SessionActor actor)) {
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "No Rowad session");
        }
        return actor;
    }

    private MeResponse view(AuthenticationService.Identity identity) {
        AuthorizationPolicy.Actor actor = identity.mustChangePassword()
                ? null : authorization.currentActor();
        List<String> permissions = actor == null ? List.of()
                : actor.grants().stream().sorted().toList();
        return new MeResponse(identity.id(), identity.username(), identity.displayName(),
                identity.mustChangePassword(), actor != null && actor.protectedManager(), permissions,
                maintenance.status().blocked());
    }
}
