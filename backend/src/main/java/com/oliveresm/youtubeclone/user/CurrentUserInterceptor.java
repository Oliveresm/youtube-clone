package com.oliveresm.youtubeclone.user;

import com.oliveresm.youtubeclone.config.SecurityConfig;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** Creates the user on the first authenticated request to any endpoint (docs/data-model.md section 5). */
@Component
public class CurrentUserInterceptor implements HandlerInterceptor {

    private final UserAccounts accounts;

    CurrentUserInterceptor(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // An internal error dispatch must not need the database, which may be the cause of the error
        if (request.getDispatcherType() == DispatcherType.REQUEST
                && has(authentication, SecurityConfig.ROLE_USER)
                && authentication.getPrincipal() instanceof Jwt token) {
            UserAccounts.Account account = accounts.findOrCreate(
                    token.getSubject(), token.getClaimAsString("name"), token.getClaimAsString("picture"));
            request.setAttribute(
                    CurrentUser.ATTRIBUTE,
                    new CurrentUser(
                            account.id(),
                            account.displayName(),
                            account.avatarUrl(),
                            has(authentication, SecurityConfig.ROLE_ADMIN)));
        }
        return true;
    }

    private static boolean has(Authentication authentication, String role) {
        return authentication != null
                && authentication.getAuthorities().stream()
                        .anyMatch(authority -> role.equals(authority.getAuthority()));
    }
}
