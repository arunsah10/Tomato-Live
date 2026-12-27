package com.tomato.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.auth.Principal;
import com.tomato.auth.Role;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class SupportController {
    record Turn(@Pattern(regexp = "user|assistant") String role, @NotBlank @Size(max = 1000) String text) {}
    record Ask(@NotBlank @Size(max = 500) String question, @JsonAlias("order_id") String orderId,
               @Size(max = 8) List<@Valid Turn> history) {}

    private final SupportService support; private final MongoTemplate db; private final LocationService locations;
    public SupportController(SupportService support, MongoTemplate db, LocationService locations) {
        this.support = support; this.db = db; this.locations = locations;
    }

    @PostMapping("/api/support/ask")
    Map<String, Object> ask(@AuthenticationPrincipal Principal p, @Valid @RequestBody Ask in) {
        p.require(Role.CUSTOMER, Role.ADMIN);
        List<Map<String, String>> history = in.history() == null ? List.of() : in.history().stream()
                .map(t -> Map.of("role", t.role(), "content", t.text())).toList();
        return support.ask(p, in.question(), in.orderId(), history);
    }

    @GetMapping("/api/admin/delays")
    Map<String, Object> delays(@AuthenticationPrincipal Principal p) {
        p.require(Role.ADMIN);
        Query q = Query.query(Criteria.where("status").nin(OrderStatus.DELIVERED, OrderStatus.CANCELLED)).limit(1000);
        List<Map<String, Object>> late = db.find(q, Order.class).stream().map(o -> {
            var d = DelayClassifier.classify(o, o.riderId != null && locations.online(o.riderId), Instant.now());
            return Map.<String, Object>of("orderId", o.id, "status", o.status, "reason", d.reason(), "minutesLate", d.minutes());
        }).filter(m -> !m.get("reason").equals("NONE")).toList();
        return Map.of("counts", late.stream().collect(Collectors.groupingBy(m -> (String) m.get("reason"), Collectors.counting())),
                "orders", late);
    }
}
