package com.tomato.dispatch;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.auth.Principal;
import com.tomato.common.Geo;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.tracking.TrackingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders/{riderId}")
public class RiderController {
    record Ping(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                @NotNull @DecimalMin("-180") @DecimalMax("180") @JsonAlias("lon") Double lng) {}
    record Stop(String type, String orderId, double lat, double lng) {}

    private final DispatchService dispatch; private final LocationService locations;
    private final TrackingService tracking; private final MongoTemplate db;
    public RiderController(DispatchService dispatch, LocationService locations, TrackingService tracking, MongoTemplate db) {
        this.dispatch = dispatch; this.locations = locations; this.tracking = tracking; this.db = db;
    }

    /** Hot path: Redis only, no MongoDB access. */
    @PostMapping("/location")
    Map<String, Object> location(@AuthenticationPrincipal Principal p, @PathVariable String riderId, @Valid @RequestBody Ping in) {
        p.requireRider(riderId);
        locations.ping(riderId, in.lat(), in.lng());
        tracking.publishLocation(riderId, in.lat(), in.lng());
        return Map.of("ok", true);
    }

    @GetMapping("/offers")
    Map<String, Object> offers(@AuthenticationPrincipal Principal p, @PathVariable String riderId) {
        p.requireRider(riderId);
        return Map.of("offers", dispatch.openOffers(riderId).stream()
                .map(f -> {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("offer_id", f.id); m.put("order_id", f.orderId); m.put("expires_at", f.expiresAt);
                    Order o = db.findById(f.orderId, Order.class);
                    if (o != null) m.put("order", o.view());
                    return m;
                }).toList());
    }

    @PostMapping("/offers/{offerId}/accept")
    Map<String, Object> accept(@AuthenticationPrincipal Principal p, @PathVariable String riderId, @PathVariable String offerId) {
        p.requireRider(riderId);
        return dispatch.accept(riderId, offerId).view();
    }

    /** Batched route: nearest next stop, never dropping an order before picking it up. */
    @GetMapping("/route")
    List<Stop> route(@AuthenticationPrincipal Principal p, @PathVariable String riderId) {
        p.requireRider(riderId);
        List<Order> open = new ArrayList<>();
        for (String id : locations.activeOrders(riderId)) {
            Order o = db.findById(id, Order.class);
            if (o != null && !o.status.terminal()) open.add(o);
        }
        List<Stop> todo = new ArrayList<>(), route = new ArrayList<>();
        for (Order o : open) todo.add(o.pickedUpAt == null
                ? new Stop("PICKUP", o.id, o.pickupLat, o.pickupLng) : new Stop("DROPOFF", o.id, o.dropLat, o.dropLng));
        double[] at = locations.position(riderId);
        while (!todo.isEmpty()) {
            double[] from = at;
            Stop next = from == null ? todo.get(0)
                    : todo.stream().min(Comparator.comparingDouble(s -> Geo.km(from[0], from[1], s.lat(), s.lng()))).get();
            todo.remove(next);
            route.add(next);
            if (next.type().equals("PICKUP")) open.stream().filter(o -> o.id.equals(next.orderId())).findFirst()
                    .ifPresent(o -> todo.add(new Stop("DROPOFF", o.id, o.dropLat, o.dropLng)));
            at = new double[]{next.lat(), next.lng()};
        }
        return route;
    }
}
