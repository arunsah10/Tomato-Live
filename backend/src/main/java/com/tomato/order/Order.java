package com.tomato.order;

import java.time.Instant;
import java.util.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("orders")
public class Order {
    public record Item(String name, int qty, double price) {}
    public record Event(OrderStatus status, Instant at) {}

    @Id public String id;
    public String customerId, restaurantId, riderId, offerId;
    public List<Item> items = new ArrayList<>();
    public double total, distanceKm;
    public String restaurantName, restaurantAddress, dropAddress, cancelledBy, cancelReason;
    public OrderStatus status;
    public Instant lastDispatchAt;
    public String paymentStatus = "PENDING";
    public double pickupLat, pickupLng, dropLat, dropLng;
    public List<String> triedRiders = new ArrayList<>();
    public List<Event> timeline = new ArrayList<>();
    public String idempotencyKey, requestHash;
    public Instant createdAt, paidAt, acceptedAt, readyAt, assignedAt, pickedUpAt, deliveredAt, cancelledAt;

    /** What the customer is told after a cancellation. */
    public String cancelMessage() {
        if (status != OrderStatus.CANCELLED) return null;
        String who = "CUSTOMER".equals(cancelledBy) ? "You cancelled this order."
                : "RESTAURANT".equals(cancelledBy)
                ? "Sorry, " + (restaurantName == null ? "the restaurant" : restaurantName) + " cancelled your order."
                : "Tomato support cancelled this order.";
        if (cancelReason != null && !cancelReason.isBlank()) who += " Reason: " + cancelReason;
        if ("REFUND_PENDING".equals(paymentStatus)) who += " Your payment of Rs " + total + " will be refunded.";
        return who;
    }

    public Map<String, Object> view() {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", id); m.put("status", status); m.put("total", total);
        m.put("paymentStatus", paymentStatus); m.put("customerId", customerId);
        m.put("restaurantId", restaurantId); m.put("riderId", riderId); m.put("items", items);
        m.put("pickup", Map.of("lat", pickupLat, "lng", pickupLng));
        m.put("dropoff", Map.of("lat", dropLat, "lng", dropLng));
        m.put("restaurantName", restaurantName); m.put("restaurantAddress", restaurantAddress);
        m.put("dropAddress", dropAddress); m.put("distanceKm", distanceKm);
        m.put("cancelledBy", cancelledBy); m.put("cancelMessage", cancelMessage());
        m.put("createdAt", createdAt); m.put("timeline", timeline);
        return m;
    }
}
