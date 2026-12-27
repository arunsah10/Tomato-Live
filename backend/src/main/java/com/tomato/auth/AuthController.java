package com.tomato.auth;

import com.tomato.common.ApiException;
import com.tomato.config.AppProps;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    record Register(@Email @NotBlank String email, @NotBlank @Size(min = 8, max = 72) String password,
                    @NotBlank @Size(max = 80) String name, @NotNull Role role,
                    @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                    @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng, @Size(max = 300) String address) {}
    public static final List<User.MenuItem> DEFAULT_MENU = List.of(new User.MenuItem("Masala dosa", 90),
            new User.MenuItem("Veg biryani", 180), new User.MenuItem("Paneer roll", 120), new User.MenuItem("Filter coffee", 40));
    record Login(@NotBlank String email, @NotBlank String password) {}

    private final MongoTemplate db; private final PasswordEncoder encoder; private final JwtService jwt;
    public AuthController(MongoTemplate db, PasswordEncoder encoder, JwtService jwt) {
        this.db = db; this.encoder = encoder; this.jwt = jwt;
    }

    @PostMapping("/register") @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> register(@Valid @RequestBody Register r) {
        if (r.role() == Role.ADMIN) throw ApiException.forbidden();
        User u = user(r.role(), r.email().toLowerCase(), r.name(), r.lat(), r.lng());
        u.passwordHash = encoder.encode(r.password());
        u.address = r.address();
        if (r.role() == Role.RESTAURANT) u.menu = DEFAULT_MENU;
        try { db.insert(u); }
        catch (DuplicateKeyException e) { throw ApiException.conflict("EMAIL_TAKEN", "Email is already registered"); }
        return session(u);
    }

    @PostMapping("/login")
    Map<String, Object> login(@Valid @RequestBody Login r) {
        User u = db.findOne(Query.query(Criteria.where("email").is(r.email().toLowerCase())), User.class);
        if (u == null || !encoder.matches(r.password(), u.passwordHash))
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Email or password is wrong");
        return session(u);
    }

    private Map<String, Object> session(User u) {
        return Map.of("id", u.id, "role", u.role, "name", u.name, "token", jwt.issue(u.id, u.role));
    }

    private static User user(Role role, String email, String name, double lat, double lng) {
        User u = new User();
        u.id = UUID.randomUUID().toString(); u.role = role; u.email = email; u.name = name;
        u.lat = lat; u.lng = lng; u.capacity = role == Role.RIDER ? 2 : 0;
        return u;
    }

    @Bean ApplicationRunner seedAdmin(AppProps props) {
        return args -> {
            if (db.exists(Query.query(Criteria.where("email").is(props.adminEmail())), User.class)) return;
            User u = user(Role.ADMIN, props.adminEmail(), "Admin", 0, 0);
            u.passwordHash = encoder.encode(props.adminPassword());
            db.insert(u);
        };
    }
}
