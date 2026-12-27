package com.tomato.auth;

import com.tomato.config.AppProps;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    private final SecretKey key;
    public JwtService(AppProps props) { key = Keys.hmacShaKeyFor(props.jwtSecret().getBytes(StandardCharsets.UTF_8)); }

    public String issue(String id, Role role) {
        return Jwts.builder().subject(id).claim("role", role.name())
                .expiration(Date.from(Instant.now().plus(Duration.ofHours(24)))).signWith(key).compact();
    }

    public Principal parse(String token) {
        var claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        return new Principal(claims.getSubject(), Role.valueOf(claims.get("role", String.class)));
    }
}
