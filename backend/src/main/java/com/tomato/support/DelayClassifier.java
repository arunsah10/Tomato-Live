package com.tomato.support;

import com.tomato.order.Order;
import com.tomato.order.OrderStatus;
import java.time.Duration;
import java.time.Instant;

/** Deterministic rules over real timestamps, so ops can trust and test the labels. */
public final class DelayClassifier {
    private DelayClassifier() {}
    public record Delay(String reason, long minutes, String explanation) {}

    public static Delay classify(Order o, boolean riderOnline, Instant now) {
        if (o.status.terminal()) return new Delay("NONE", 0, "The order is " + o.status + ".");
        if (!"PAID".equals(o.paymentStatus)) return over(o.createdAt, now, 5, "AWAITING_PAYMENT", "Payment has not been confirmed.");
        if (o.status == OrderStatus.PLACED) return over(o.paidAt, now, 3, "RESTAURANT_NOT_ACCEPTED", "The restaurant has not accepted the order.");
        if (o.status == OrderStatus.ACCEPTED) return over(o.acceptedAt, now, 20, "KITCHEN_SLOW", "The restaurant is still preparing the food.");
        if (o.riderId == null) return over(o.readyAt, now, 2, "NO_RIDER_AVAILABLE", "The food is ready but no rider has accepted yet.");
        if (!riderOnline) return new Delay("RIDER_OFFLINE", 0, "The rider's location has not updated for over a minute.");
        if (o.status == OrderStatus.READY) return over(o.assignedAt, now, 10, "RIDER_SLOW_TO_PICKUP", "The rider has not picked up the food yet.");
        return over(o.pickedUpAt, now, 30, "TRANSIT_SLOW", "The rider is on the way but taking longer than usual.");
    }

    private static Delay over(Instant since, Instant now, int allowedMinutes, String reason, String why) {
        long m = since == null ? 0 : Duration.between(since, now).toMinutes();
        return m > allowedMinutes ? new Delay(reason, m - allowedMinutes, why)
                : new Delay("NONE", 0, "No delay detected so far.");
    }
}
