package com.tomato.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.Principal;
import com.tomato.auth.Role;
import com.tomato.auth.User;
import com.tomato.common.ApiException;
import com.tomato.common.Geo;
import com.tomato.dispatch.DispatchService;
import com.tomato.tracking.TrackingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class OrderService {
    public static final double MAX_DELIVERY_KM = 20;
    public record ItemIn(@NotBlank String name, @JsonAlias("quantity") @Min(1) @Max(100) Integer qty,
                         @PositiveOrZero @Max(1_000_000) Double price) {}
    public record Point(@DecimalMin("-85") @DecimalMax("85") double lat, @DecimalMin("-180") @DecimalMax("180") double lng) {}
    public record Create(@NotBlank @JsonAlias("restaurant_id") String restaurantId,
                         @NotEmpty @Size(max = 50) List<@Valid ItemIn> items,
                         @Valid @JsonAlias({"delivery_location", "deliveryLocation"}) Point dropoff) {}
    public record Created(Order order, boolean replayed) {}

    private final MongoTemplate db; private final ObjectMapper json;
    private final DispatchService dispatch; private final TrackingService tracking;
    public OrderService(MongoTemplate db, ObjectMapper json, DispatchService dispatch, TrackingService tracking) {
        this.db = db; this.json = json; this.dispatch = dispatch; this.tracking = tracking;
    }

    /** Idempotent: the unique index on (customerId, idempotencyKey) decides the winner of concurrent retries. */
    public Created create(Principal p, String key, Create in) {
        p.require(Role.CUSTOMER);
        if (key == null || key.isBlank() || key.length() > 200) throw ApiException.bad("Idempotency-Key header is required (max 200 chars)");
        User customer = db.findById(p.id(), User.class);
        User restaurant = db.findById(in.restaurantId(), User.class);
        if (customer == null) throw ApiException.notFound("Customer");
        if (restaurant == null || restaurant.role != Role.RESTAURANT) throw ApiException.notFound("Restaurant");

        Order o = new Order();
        o.id = UUID.randomUUID().toString();
        o.customerId = p.id(); o.restaurantId = restaurant.id;
        o.items = in.items().stream().map(i -> price(restaurant, i)).toList();
        o.total = Math.round(o.items.stream().mapToDouble(i -> i.price() * i.qty()).sum() * 100) / 100.0;
        o.restaurantName = restaurant.name; o.restaurantAddress = restaurant.address;
        o.pickupLat = restaurant.lat; o.pickupLng = restaurant.lng;
        o.dropLat = in.dropoff() == null ? customer.lat : in.dropoff().lat();
        o.dropLng = in.dropoff() == null ? customer.lng : in.dropoff().lng();
        o.dropAddress = in.dropoff() == null ? customer.address : null;
        double km = Geo.km(o.pickupLat, o.pickupLng, o.dropLat, o.dropLng);
        o.distanceKm = Math.round(km * 10) / 10.0;
        o.status = OrderStatus.PLACED;
        o.createdAt = Instant.now();
        o.timeline.add(new Order.Event(OrderStatus.PLACED, o.createdAt));
        o.idempotencyKey = key;
        o.requestHash = hash(in);
        Order earlier = db.findOne(Query.query(Criteria.where("customerId").is(p.id()).and("idempotencyKey").is(key)), Order.class);
        if (earlier == null && km > MAX_DELIVERY_KM)
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUT_OF_DELIVERY_AREA",
                    "You are out of the delivery area. This restaurant is more than 20 km from your address");
        try {
            db.insert(o);
        } catch (DuplicateKeyException e) {
            Order prior = db.findOne(Query.query(Criteria.where("customerId").is(p.id()).and("idempotencyKey").is(key)), Order.class);
            if (prior == null || !prior.requestHash.equals(o.requestHash))
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED", "This key was used with a different request");
            return new Created(prior, true);
        }
        tracking.cacheOrder(o);
        return new Created(o, false);
    }

    /** Restaurants with a menu set the price; test restaurants without one take the price sent. */
    private Order.Item price(User restaurant, ItemIn i) {
        int qty = i.qty() == null ? 1 : i.qty();
        if (restaurant.menu.isEmpty()) return new Order.Item(i.name(), qty, i.price() == null ? 100 : i.price());
        return restaurant.menu.stream().filter(m -> m.name().equalsIgnoreCase(i.name())).findFirst()
                .map(m -> new Order.Item(m.name(), qty, m.price()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ITEM_NOT_ON_MENU",
                        i.name() + " is not on this menu"));
    }

    private String hash(Create in) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(in).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Orders the caller has no stake in are reported as not found. */
    public Order get(Principal p, String id) {
        Order o = db.findById(id, Order.class);
        if (o == null || !owns(p, o)) throw ApiException.notFound("Order");
        return o;
    }

    private boolean owns(Principal p, Order o) {
        return switch (p.role()) {
            case ADMIN -> true;
            case CUSTOMER -> p.id().equals(o.customerId);
            case RESTAURANT -> p.id().equals(o.restaurantId);
            case RIDER -> p.id().equals(o.riderId);
        };
    }

    public List<Order> list(Principal p) {
        Query q = new Query();
        if (p.role() != Role.ADMIN) {
            String field = switch (p.role()) { case CUSTOMER -> "customerId"; case RESTAURANT -> "restaurantId"; default -> "riderId"; };
            q.addCriteria(Criteria.where(field).is(p.id()));
        }
        return db.find(q.with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(50), Order.class);
    }

    public Order transition(Principal p, String id, OrderStatus next, String reason) {
        Order o = get(p, id);
        boolean allowed = p.role() == Role.ADMIN || switch (next) {
            case ACCEPTED, READY -> p.role() == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> p.role() == Role.RIDER;
            case CANCELLED -> (p.role() == Role.CUSTOMER && o.status == OrderStatus.PLACED)
                    || (p.role() == Role.RESTAURANT && o.status != OrderStatus.PICKED_UP);
            case PLACED -> false;
        };
        if (!o.status.canMoveTo(next))
            throw ApiException.conflict("ILLEGAL_TRANSITION", "Cannot move from " + o.status + " to " + next);
        if (!allowed) throw ApiException.forbidden();
        if (next == OrderStatus.ACCEPTED && !"PAID".equals(o.paymentStatus))
            throw ApiException.conflict("PAYMENT_REQUIRED", "The order can be accepted only after payment succeeds");

        Instant now = Instant.now();
        Criteria where = Criteria.where("_id").is(id).and("status").is(o.status);
        if (next == OrderStatus.PICKED_UP) where = where.and("riderId").ne(null);
        Update u = new Update().set("status", next).push("timeline", new Order.Event(next, now));
        switch (next) {
            case ACCEPTED -> u.set("acceptedAt", now);
            case READY -> u.set("readyAt", now);
            case PICKED_UP -> u.set("pickedUpAt", now);
            case DELIVERED -> u.set("deliveredAt", now);
            case CANCELLED -> {
                u.set("cancelledAt", now).set("cancelledBy", p.role().name());
                if (reason != null) u.set("cancelReason", reason);
            }
            default -> { }
        }
        Order updated = db.findAndModify(Query.query(where), u, FindAndModifyOptions.options().returnNew(true), Order.class);
        if (updated == null) throw ApiException.conflict("ILLEGAL_TRANSITION", "The order changed or has no rider yet; reload and retry");

        if (next == OrderStatus.CANCELLED && "PAID".equals(updated.paymentStatus))
        {
            db.updateFirst(Query.query(Criteria.where("_id").is(id)), Update.update("paymentStatus", "REFUND_PENDING"), Order.class);
            updated.paymentStatus = "REFUND_PENDING";
        }
        tracking.cacheOrder(updated);
        if (next.terminal()) dispatch.release(updated);
        if (next == OrderStatus.READY) dispatch.enqueue(id);
        tracking.publishStatus(updated);
        return updated;
    }
}
