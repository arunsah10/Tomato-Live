package com.tomato.auth;

import com.tomato.common.ApiException;
import com.tomato.common.Geo;
import com.tomato.order.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class ProfileController {
    record Address(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                   @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng, @Size(max = 300) String address) {}

    private final MongoTemplate db;
    public ProfileController(MongoTemplate db) { this.db = db; }

    private User me(Principal p) {
        User u = db.findById(p.id(), User.class);
        if (u == null) throw ApiException.notFound("Account");
        return u;
    }

    private static Map<String, Object> view(User u) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", u.id); m.put("name", u.name); m.put("role", u.role);
        m.put("lat", u.lat); m.put("lng", u.lng); m.put("address", u.address);
        return m;
    }

    @GetMapping("/me")
    Map<String, Object> profile(@AuthenticationPrincipal Principal p) { return view(me(p)); }

    /** Orders already placed keep the address they were placed with. */
    @PutMapping("/me/address")
    Map<String, Object> address(@AuthenticationPrincipal Principal p, @Valid @RequestBody Address in) {
        User u = me(p);
        db.updateFirst(Query.query(Criteria.where("_id").is(u.id)),
                new Update().set("lat", in.lat()).set("lng", in.lng()).set("address", in.address()), User.class);
        u.lat = in.lat(); u.lng = in.lng(); u.address = in.address();
        return view(u);
    }

    /** Restaurants within 20 km of the customer's saved address, nearest first. */
    @GetMapping("/restaurants")
    List<Map<String, Object>> restaurants(@AuthenticationPrincipal Principal p,
                                          @RequestParam(required = false) String q) {
        p.require(Role.CUSTOMER);
        User c = me(p);
        double km = OrderService.MAX_DELIVERY_KM;
        // indexed bounding box first, exact distance second
        double dLat = km / 110, dLng = km / (110 * Math.cos(Math.toRadians(c.lat)));
        Query query = Query.query(Criteria.where("role").is(Role.RESTAURANT).and("menu.0").exists(true)
                .and("lat").gte(c.lat - dLat).lte(c.lat + dLat)
                .and("lng").gte(c.lng - dLng).lte(c.lng + dLng));
        String search = q == null ? "" : q.trim().toLowerCase();
        return db.find(query, User.class).stream()
                .filter(r -> r.name.toLowerCase().contains(search))
                .map(r -> {
                    var m = view(r);
                    m.put("distanceKm", Math.round(Geo.km(c.lat, c.lng, r.lat, r.lng) * 10) / 10.0);
                    m.put("menu", r.menu);
                    return m;
                })
                .filter(m -> (double) m.get("distanceKm") <= km)
                .sorted(Comparator.comparingDouble(m -> (double) m.get("distanceKm")))
                .limit(50).toList();
    }
}
