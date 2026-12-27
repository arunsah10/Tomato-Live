package com.tomato.tracking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** SSE gateway. Events travel over Redis pub/sub, so any instance can serve any subscriber. */
@Service
public class TrackingService {
    private final StringRedisTemplate redis; private final ObjectMapper json; private final LocationService locations;
    private final Map<String, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    public TrackingService(StringRedisTemplate redis, ObjectMapper json, LocationService locations) {
        this.redis = redis; this.json = json; this.locations = locations;
    }

    /** What ETA needs, kept in Redis so that location pings never read MongoDB. */
    public void cacheOrder(Order o) {
        String key = "trk:" + o.id;
        redis.opsForHash().putAll(key, Map.of(
                "status", o.status.name(),
                "plat", String.valueOf(o.pickupLat), "plng", String.valueOf(o.pickupLng),
                "dlat", String.valueOf(o.dropLat), "dlng", String.valueOf(o.dropLng),
                "accepted", String.valueOf(o.acceptedAt == null ? 0 : o.acceptedAt.getEpochSecond())));
        redis.expire(key, Duration.ofHours(24));
    }

    private Integer eta(String orderId, double[] rider) {
        Map<Object, Object> h = redis.opsForHash().entries("trk:" + orderId);
        if (h.isEmpty()) return null;
        OrderStatus status = OrderStatus.valueOf((String) h.get("status"));
        if (status.terminal()) return null;
        long accepted = Long.parseLong((String) h.get("accepted"));
        int prepLeft = status == OrderStatus.READY || status == OrderStatus.PICKED_UP ? 0
                : accepted == 0 ? Eta.PREP_SECONDS
                : (int) Math.max(0, accepted + Eta.PREP_SECONDS - Instant.now().getEpochSecond());
        return Eta.seconds(status == OrderStatus.PICKED_UP, prepLeft, rider,
                num(h, "plat"), num(h, "plng"), num(h, "dlat"), num(h, "dlng"));
    }

    private static double num(Map<Object, Object> h, String k) { return Double.parseDouble((String) h.get(k)); }

    public Map<String, Object> snapshot(Order o) {
        double[] pos = o.riderId == null || o.status.terminal() ? null : locations.position(o.riderId);
        var m = new LinkedHashMap<String, Object>();
        m.put("orderId", o.id); m.put("status", o.status); m.put("riderId", o.riderId);
        m.put("location", pos == null ? null : Map.of("lat", pos[0], "lng", pos[1]));
        m.put("etaSeconds", eta(o.id, pos));
        return m;
    }

    public void publishStatus(Order o) { publish(o.id, "status", snapshot(o)); }

    public void publishLocation(String riderId, double lat, double lng) {
        for (String orderId : locations.activeOrders(riderId)) {
            var m = new LinkedHashMap<String, Object>();
            m.put("orderId", orderId); m.put("riderId", riderId);
            m.put("location", Map.of("lat", lat, "lng", lng));
            m.put("etaSeconds", eta(orderId, new double[]{lat, lng}));
            publish(orderId, "location", m);
        }
    }

    private void publish(String orderId, String event, Object data) {
        try {
            redis.convertAndSend("track:" + orderId, json.writeValueAsString(Map.of("event", event, "data", data)));
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public SseEmitter subscribe(Order o) {
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(30).toMillis());
        List<SseEmitter> list = subscribers.computeIfAbsent(o.id, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        Runnable drop = () -> subscribers.computeIfPresent(o.id, (k, v) -> { v.remove(emitter); return v.isEmpty() ? null : v; });
        emitter.onCompletion(drop);
        emitter.onTimeout(drop);
        emitter.onError(e -> drop.run());
        send(emitter, SseEmitter.event().name("snapshot").data(snapshot(o), MediaType.APPLICATION_JSON));
        return emitter;
    }

    private void send(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try { emitter.send(event); }
        catch (Exception e) { emitter.completeWithError(e); }
    }

    private void relay(String channel, String payload) {
        List<SseEmitter> list = subscribers.get(channel.substring("track:".length()));
        if (list == null) return;
        try {
            var node = json.readTree(payload);
            for (SseEmitter e : list) send(e, SseEmitter.event().name(node.get("event").asText())
                    .data(node.get("data").toString()));
        } catch (IOException ex) { throw new IllegalStateException(ex); }
    }

    @Scheduled(fixedDelay = 15000)
    public void heartbeat() {
        subscribers.values().forEach(l -> l.forEach(e -> send(e, SseEmitter.event().comment("ping"))));
    }

    @Bean RedisMessageListenerContainer trackingListener(RedisConnectionFactory factory) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener((msg, pattern) -> relay(
                new String(msg.getChannel(), StandardCharsets.UTF_8),
                new String(msg.getBody(), StandardCharsets.UTF_8)), new PatternTopic("track:*"));
        return container;
    }
}
