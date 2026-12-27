package com.tomato.eval;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.auth.JwtService;
import com.tomato.auth.Role;
import com.tomato.auth.User;
import com.tomato.common.ApiException;
import com.tomato.config.AppProps;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class EvalController {
    record Near(@DecimalMin("-85") @DecimalMax("85") double lat, @DecimalMin("-180") @DecimalMax("180") double lng) {}
    record Actors(@Min(0) @Max(1000) int riders, @Min(0) @Max(1000) int restaurants, @Min(0) @Max(1000) int customers,
                  @NotNull @Valid Near near, @JsonAlias("riderCapacity") @Min(1) @Max(10) Integer rider_capacity) {}

    private final MongoTemplate db; private final JwtService jwt; private final AppProps props;
    public EvalController(MongoTemplate db, JwtService jwt, AppProps props) { this.db = db; this.jwt = jwt; this.props = props; }

    @PostMapping("/api/eval/actors")
    Map<String, Object> actors(@Valid @RequestBody Actors in) {
        if (!props.evalEnabled()) throw ApiException.notFound("Endpoint");
        int capacity = in.rider_capacity() == null ? 2 : in.rider_capacity();
        return Map.of("riders", make(Role.RIDER, in.riders(), in.near(), 0, capacity),
                "restaurants", make(Role.RESTAURANT, in.restaurants(), in.near(), 0.002, 0),
                "customers", make(Role.CUSTOMER, in.customers(), in.near(), 0.015, 0));
    }

    private List<Map<String, Object>> make(Role role, int n, Near near, double jitter, int capacity) {
        List<User> users = new ArrayList<>();
        var random = ThreadLocalRandom.current();
        for (int i = 0; i < n; i++) {
            User u = new User();
            u.id = UUID.randomUUID().toString(); u.role = role; u.name = role.name().toLowerCase() + "-" + (i + 1);
            u.lat = near.lat() + (jitter == 0 ? 0 : random.nextDouble(-jitter, jitter));
            u.lng = near.lng() + (jitter == 0 ? 0 : random.nextDouble(-jitter, jitter));
            u.capacity = capacity;
            users.add(u);
        }
        db.insertAll(users);
        return users.stream().map(u -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", u.id); m.put("token", jwt.issue(u.id, u.role));
            if (role == Role.RIDER) m.put("capacity", u.capacity);
            return (Map<String, Object>) m;
        }).toList();
    }
}
