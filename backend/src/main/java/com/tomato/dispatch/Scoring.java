package com.tomato.dispatch;

import com.tomato.common.Geo;
import com.tomato.order.Order;
import java.util.List;

public final class Scoring {
    private Scoring() {}

    /** Batch when pickups are together and one trip to both homes adds at most 2 km over the longer single trip. */
    public static boolean batchable(Order next, List<Order> carried) {
        return !carried.isEmpty() && carried.stream().allMatch(o -> o.pickedUpAt == null
                && Geo.km(o.pickupLat, o.pickupLng, next.pickupLat, next.pickupLng) <= 0.5
                && detourKm(next.pickupLat, next.pickupLng, o.dropLat, o.dropLng, next.dropLat, next.dropLng) <= 2.0);
    }

    public static double detourKm(double lat, double lng, double aLat, double aLng, double bLat, double bLng) {
        double a = Geo.km(lat, lng, aLat, aLng), b = Geo.km(lat, lng, bLat, bLng), between = Geo.km(aLat, aLng, bLat, bLng);
        return Math.min(a, b) + between - Math.max(a, b);
    }

    /** Lower is better. Surge makes a batchable rider more attractive, because free riders are scarce. */
    public static double score(double distanceKm, boolean batchable, double surge) {
        return distanceKm - (batchable ? (surge > 1 ? 3.0 : 1.0) : 0);
    }
}
