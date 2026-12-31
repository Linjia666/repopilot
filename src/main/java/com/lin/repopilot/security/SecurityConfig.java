package com.lin.repopilot.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.AppUserMapper;
import com.lin.repopilot.model.entity.AppUser;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * Session-cookie authentication with CSRF protection for the single-instance SPA.
 * Public endpoints: /api/health, /api/auth/login, /api/auth/csrf and the four machine-to-machine
 * POST ingestion endpoints that keep their own fail-closed X-Ingest-Token check. Every other
 * endpoint requires an authenticated session; write operations are additionally restricted by
 * method-level @PreAuthorize role checks on the controllers.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private static final String[] MACHINE_POST_PATHS = {
            "/api/events",
            "/api/runtime/logs",
            "/api/runtime/business-records",
            "/api/runtime/pull"
    };

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(AppUserMapper userMapper) {
        return username -> {
            AppUser user = userMapper.findByUsername(username);
            if (user == null) {
                throw new UsernameNotFoundException("用户不存在");
            }
            return User.withUsername(user.getUsername())
                    .password(user.getPasswordHash())
                    .roles(user.getRole())
                    .disabled(!Boolean.TRUE.equals(user.getEnabled()))
                    .build();
        };
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        AuthenticationEntryPoint entryPoint = (request, response, ex) ->
                writeError(objectMapper, response, HttpServletResponse.SC_UNAUTHORIZED,
                        ErrorCode.AUTH_REQUIRED, "未登录或登录已失效");
        AccessDeniedHandler deniedHandler = (request, response, ex) ->
                writeError(objectMapper, response, HttpServletResponse.SC_FORBIDDEN,
                        ErrorCode.FORBIDDEN, "无权限执行该操作");

        CsrfTokenRequestAttributeHandler csrfRequestHandler = new CsrfTokenRequestAttributeHandler();
        csrfRequestHandler.setCsrfRequestAttributeName(null);

        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(csrfRequestHandler)
                        .ignoringRequestMatchers(SecurityConfig::isMachinePost))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/api/health", "/api/auth/login", "/api/auth/csrf", "/error").permitAll()
                        .requestMatchers(SecurityConfig::isMachinePost).permitAll()
                        .anyRequest().authenticated());
        return http.build();
    }

    @Bean
    public ServletContextInitializer sessionTimeoutInitializer(
            @Value("${REPOPILOT_SESSION_TIMEOUT_MINUTES:480}") int minutes) {
        return servletContext -> servletContext.setSessionTimeout(minutes);
    }

    private static boolean isMachinePost(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        for (String candidate : MACHINE_POST_PATHS) {
            if (candidate.equals(path)) {
                return true;
            }
        }
        return false;
    }

    private static void writeError(ObjectMapper objectMapper, HttpServletResponse response,
                                   int status, ErrorCode code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(code.name(), message));
    }
}
