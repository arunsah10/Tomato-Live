package com.tomato.tracking;

import com.tomato.common.Geo;

public final class Eta {
    private Eta() {}
    public static final int PREP_SECONDS = 15 * 60;

    /** City riding: 20 km/h, roads 1.3x longer than a straight line. */
    public static int travel(double lat1, double lng1, double lat2, double lng2) {
        return (int) Math.round(Geo.km(lat1, lng1, lat2, lng2) * 1.3 / 20 * 3600);
    }

    /** rider may be null (none assigned or offline). */
    public static int seconds(boolean pickedUp, int prepLeft, double[] rider,
                              double pLat, double pLng, double dLat, double dLng) {
        if (pickedUp) return rider == null ? travel(pLat, pLng, dLat, dLng) : travel(rider[0], rider[1], dLat, dLng);
        int toPickup = rider == null ? 300 : travel(rider[0], rider[1], pLat, pLng);
        return Math.max(prepLeft, toPickup) + travel(pLat, pLng, dLat, dLng);
    }
}
