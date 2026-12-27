package com.tomato.location;

import java.util.*;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Latest position only, in a Redis GEO set; a second sorted set records when each rider was last heard. */
@Service
public class LocationService {
    private static final String GEO = "riders:geo", SEEN = "riders:seen";
    public static final long OFFLINE_AFTER_MS = 60_000;
    // one atomic script so a ping arriving mid-sweep is never removed
    private static final DefaultRedisScript<Long> SWEEP = new DefaultRedisScript<>("""
            local ids = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1])
            for _, id in ipairs(ids) do
              redis.call('ZREM', KEYS[1], id)
              redis.call('ZREM', KEYS[2], id)
            end
            return #ids
            """, Long.class);

    private final StringRedisTemplate redis;
    public LocationService(StringRedisTemplate redis) { this.redis = redis; }

    public void ping(String riderId, double lat, double lng) {
        redis.opsForGeo().add(GEO, new Point(lng, lat), riderId);
        redis.opsForZSet().add(SEEN, riderId, System.currentTimeMillis());
    }

    public boolean online(String riderId) {
        Double seen = redis.opsForZSet().score(SEEN, riderId);
        return seen != null && System.currentTimeMillis() - seen < OFFLINE_AFTER_MS;
    }

    public long onlineCount() {
        Long n = redis.opsForZSet().count(SEEN, System.currentTimeMillis() - OFFLINE_AFTER_MS, Double.MAX_VALUE);
        return n == null ? 0 : n;
    }

    /** riderId to distance in km, nearest first, online riders only. */
    public Map<String, Double> nearest(double lat, double lng, double radiusKm, int limit) {
        var found = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusKm, Metrics.KILOMETERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().sortAscending().limit(limit));
        Map<String, Double> out = new LinkedHashMap<>();
        if (found == null) return out;
        Set<String> fresh = redis.opsForZSet().rangeByScore(SEEN, System.currentTimeMillis() - OFFLINE_AFTER_MS, Double.MAX_VALUE);
        found.forEach(r -> {
            String id = r.getContent().getName();
            if (fresh != null && fresh.contains(id)) out.put(id, r.getDistance().getValue());
        });
        return out;
    }

    /** {lat, lng}, or null when the rider is offline. */
    public double[] position(String riderId) {
        if (!online(riderId)) return null;
        List<Point> p = redis.opsForGeo().position(GEO, riderId);
        return p == null || p.isEmpty() || p.get(0) == null ? null : new double[]{p.get(0).getY(), p.get(0).getX()};
    }

    public void assign(String riderId, String orderId) { redis.opsForSet().add("rider:" + riderId + ":orders", orderId); }
    public void unassign(String riderId, String orderId) { redis.opsForSet().remove("rider:" + riderId + ":orders", orderId); }
    public Set<String> activeOrders(String riderId) {
        Set<String> s = redis.opsForSet().members("rider:" + riderId + ":orders");
        return s == null ? Set.of() : s;
    }

    @Scheduled(fixedDelay = 5000)
    public void sweepOffline() {
        redis.execute(SWEEP, List.of(GEO, SEEN), String.valueOf(System.currentTimeMillis() - OFFLINE_AFTER_MS));
    }
}
