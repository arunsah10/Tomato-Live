package com.tomato.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.Errors;
import com.tomato.config.AppProps;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfig {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean SecurityFilterChain chain(HttpSecurity http, JwtService jwt, AppProps props,
                                    StringRedisTemplate redis, ObjectMapper json) throws Exception {
        var cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(List.of(props.corsOrigins()));
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "OPTIONS"));
        cors.setAllowedHeaders(List.of("*"));
        cors.setExposedHeaders(List.of("Idempotent-Replayed", "Retry-After"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);

        http.csrf(c -> c.disable()).cors(c -> c.configurationSource(source))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/auth/**", "/api/payments/webhook", "/api/eval/**", "/docs", "/docs/**",
                        "/swagger-ui/**", "/v3/api-docs/**", "/actuator/health").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> write(res, json, 401, "UNAUTHENTICATED", "A valid bearer token is required"))
                .accessDeniedHandler((req, res, ex) -> write(res, json, 403, "FORBIDDEN", "Access denied")))
            .addFilterBefore(new JwtAndRateFilter(jwt, props, redis, json), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static void write(HttpServletResponse res, ObjectMapper json, int status, String code, String msg) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        json.writeValue(res.getOutputStream(), Errors.body(code, msg, List.of()));
    }

    /** Reads the JWT, then applies a fixed-window rate limit per user (or per IP when anonymous). */
    static class JwtAndRateFilter extends OncePerRequestFilter {
        private final JwtService jwt; private final AppProps props;
        private final StringRedisTemplate redis; private final ObjectMapper json;
        JwtAndRateFilter(JwtService jwt, AppProps props, StringRedisTemplate redis, ObjectMapper json) {
            this.jwt = jwt; this.props = props; this.redis = redis; this.json = json;
        }

        @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String header = req.getHeader("Authorization");
            String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
            // EventSource cannot send headers, so the tracking stream alone may use ?token=
            if (token == null && req.getRequestURI().endsWith("/track")) token = req.getParameter("token");
            Principal p = null;
            if (token != null) {
                try {
                    p = jwt.parse(token);
                    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                            p, null, List.of(new SimpleGrantedAuthority("ROLE_" + p.role()))));
                } catch (Exception ignored) { /* stays anonymous -> 401 */ }
            }
            String path = req.getRequestURI();
            boolean auth = path.startsWith("/api/auth/");
            if (auth || p != null) {
                String key = "rl:" + (auth ? "auth:" + req.getRemoteAddr() : p.id()) + ":" + (System.currentTimeMillis() / 60_000);
                Long n = redis.opsForValue().increment(key);
                if (n != null && n == 1) redis.expire(key, Duration.ofMinutes(2));
                int limit = auth ? props.rateLimit().authPerMinute() : props.rateLimit().perMinute();
                if (n != null && n > limit) {
                    res.setHeader("Retry-After", "60");
                    write(res, json, 429, "RATE_LIMITED", "Too many requests");
                    return;
                }
            }
            chain.doFilter(req, res);
        }
    }
}
