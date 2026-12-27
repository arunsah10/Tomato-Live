package com.tomato;

import static org.junit.jupiter.api.Assertions.*;

import com.tomato.auth.Principal;
import com.tomato.auth.Role;
import com.tomato.auth.User;
import com.tomato.dispatch.DispatchService;
import com.tomato.dispatch.Offer;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderService;
import com.tomato.order.OrderStatus;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest(properties = "app.dispatch.offer-seconds=30")
@Testcontainers(disabledWithoutDocker = true)
class RaceIntegrationTest {
    @Container @ServiceConnection static MongoDBContainer mongo = new MongoDBContainer("mongo:7");
    @Container @ServiceConnection static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.1");
    @Container @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Autowired MongoTemplate db;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired DispatchService dispatch;
    @Autowired LocationService locations;
    @Autowired OrderService orders;

    @BeforeEach void clean() {
        db.remove(new Query(), Order.class);
        db.remove(new Query(), Offer.class);
        db.remove(new Query(), User.class);
        redisTemplate.delete(List.of("riders:geo", "riders:seen"));
    }

    private User user(Role role, int capacity) {
        User u = new User();
        u.id = UUID.randomUUID().toString(); u.role = role; u.name = role.name();
        u.email = u.id + "@t.local"; u.lat = 12.9716; u.lng = 77.5946; u.capacity = capacity;
        return db.insert(u);
    }

    private User rider(int capacity) {
        User r = user(Role.RIDER, capacity);
        locations.ping(r.id, r.lat, r.lng);
        return r;
    }

    private Order ready() {
        Order o = new Order();
        o.id = UUID.randomUUID().toString(); o.idempotencyKey = o.id; o.customerId = "c"; o.restaurantId = "r";
        o.status = OrderStatus.READY; o.paymentStatus = "PAID"; o.createdAt = o.readyAt = Instant.now();
        o.pickupLat = o.dropLat = 12.9716; o.pickupLng = o.dropLng = 77.5946;
        return db.insert(o);
    }

    private Order place(User customer, User restaurant, String key) {
        var body = new OrderService.Create(restaurant.id, List.of(new OrderService.ItemIn("Dosa", 1, 80.0)), null);
        return orders.create(new Principal(customer.id, Role.CUSTOMER), key, body).order();
    }

    @Test void restaurantBeyond20KmIsRefused() {
        User customer = user(Role.CUSTOMER, 0), restaurant = user(Role.RESTAURANT, 0);
        restaurant.lat += 0.25; // about 28 km north
        db.save(restaurant);
        assertThrows(RuntimeException.class, () -> place(customer, restaurant, "far"));
        assertEquals(0, db.count(new Query(), Order.class));
    }

    @Test void restaurantCancelTellsTheCustomerAndFreesTheRider() {
        User customer = user(Role.CUSTOMER, 0), restaurant = user(Role.RESTAURANT, 0), r = rider(2);
        Order o = place(customer, restaurant, "cancel");
        db.updateFirst(Query.query(Criteria.where("_id").is(o.id)),
                Update.update("status", OrderStatus.READY).set("paymentStatus", "PAID"), Order.class);
        dispatch.dispatch(o.id);
        await(() -> !dispatch.openOffers(r.id).isEmpty());
        Order cancelled = orders.transition(new Principal(restaurant.id, Role.RESTAURANT), o.id, OrderStatus.CANCELLED, "Out of stock");
        assertTrue(cancelled.cancelMessage().contains("refunded"));
        assertTrue(db.findById(r.id, User.class).slots.isEmpty());
        assertTrue(dispatch.openOffers(r.id).isEmpty());
    }

    private static <T> List<T> parallel(int n, Callable<T> task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            var start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) futures.add(pool.submit(() -> { start.await(); return task.call(); }));
            start.countDown();
            List<T> out = new ArrayList<>();
            for (var f : futures) out.add(f.get(30, TimeUnit.SECONDS));
            return out;
        }
    }

    @Test void parallelDispatchMakesOneOffer() throws Exception {
        for (int i = 0; i < 10; i++) rider(2);
        Order o = ready();
        parallel(20, () -> { dispatch.dispatch(o.id); return true; });
        assertEquals(1, db.count(Query.query(Criteria.where("orderId").is(o.id).and("status").is("PENDING")), Offer.class));
        assertEquals(1, db.findAll(User.class).stream().mapToInt(u -> u.slots.size()).sum());
    }

    @Test void capacityIsNeverExceeded() throws Exception {
        User r = rider(2);
        List<Order> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(ready());
        var next = new java.util.concurrent.atomic.AtomicInteger();
        parallel(20, () -> { dispatch.dispatch(many.get(next.getAndIncrement()).id); return true; });
        assertTrue(db.findById(r.id, User.class).slots.size() <= 2);
        assertTrue(dispatch.openOffers(r.id).size() <= 2);
    }

    @Test void parallelAcceptIsIdempotentForOneRider() throws Exception {
        User r = rider(2);
        Order o = ready();
        dispatch.dispatch(o.id);
        await(() -> !dispatch.openOffers(r.id).isEmpty());
        String offerId = dispatch.openOffers(r.id).get(0).id;
        parallel(10, () -> {
            try { dispatch.accept(r.id, offerId); } catch (RuntimeException ignored) { }
            return true;
        });
        assertEquals(r.id, db.findById(o.id, Order.class).riderId);
        assertEquals(List.of(o.id), db.findById(r.id, User.class).slots);
    }

    @Test void lateAcceptIsRejected() {
        User r = rider(2);
        Order o = ready();
        dispatch.dispatch(o.id);
        await(() -> !dispatch.openOffers(r.id).isEmpty());
        String offerId = dispatch.openOffers(r.id).get(0).id;
        db.updateFirst(Query.query(Criteria.where("_id").is(offerId)),
                Update.update("expiresAt", Instant.now().minusSeconds(1)), Offer.class);
        assertThrows(RuntimeException.class, () -> dispatch.accept(r.id, offerId));
        assertNull(db.findById(o.id, Order.class).riderId);
    }

    @Test void concurrentRetriesCreateOneOrder() throws Exception {
        User customer = user(Role.CUSTOMER, 0), restaurant = user(Role.RESTAURANT, 0);
        var body = new OrderService.Create(restaurant.id, List.of(new OrderService.ItemIn("Dosa", 2, 80.0)), null);
        var ids = parallel(10, () -> orders.create(new Principal(customer.id, Role.CUSTOMER), "key-1", body).order().id);
        assertEquals(1, new HashSet<>(ids).size());
        assertEquals(1, db.count(new Query(), Order.class));
    }

    private static void await(BooleanSupplierX condition) {
        long end = System.currentTimeMillis() + 10_000;
        while (!condition.get()) {
            if (System.currentTimeMillis() > end) fail("timed out");
            try { Thread.sleep(50); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        }
    }
    interface BooleanSupplierX { boolean get(); }
}
