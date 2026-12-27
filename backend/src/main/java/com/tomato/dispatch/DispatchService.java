package com.tomato.dispatch;

import static com.tomato.config.InfraConfig.DISPATCH_TOPIC;

import com.mongodb.client.result.UpdateResult;
import com.tomato.auth.User;
import com.tomato.common.ApiException;
import com.tomato.config.AppProps;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderStatus;
import com.tomato.tracking.TrackingService;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Safety rules, each enforced by one atomic database operation:
 *  1. a rider slot is reserved only while slots.size < capacity;
 *  2. a unique partial index allows one PENDING offer per order;
 *  3. an offer leaves PENDING exactly once (accept needs expiresAt > now, expiry needs expiresAt <= now);
 *  4. riderId is written only while it is still null and the order still points at that offer.
 */
@Service
public class DispatchService {
    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private final MongoTemplate db; private final KafkaTemplate<String, String> kafka;
    private final LocationService locations; private final TrackingService tracking; private final AppProps props;

    public DispatchService(MongoTemplate db, KafkaTemplate<String, String> kafka, LocationService locations,
                           TrackingService tracking, AppProps props) {
        this.db = db; this.kafka = kafka; this.locations = locations; this.tracking = tracking; this.props = props;
    }

    /** A lost message is harmless: reconcile() publishes it again. */
    public void enqueue(String orderId) {
        kafka.send(DISPATCH_TOPIC, orderId, orderId).whenComplete((r, e) -> {
            if (e != null) log.warn("Could not queue order {}: {}", orderId, e.toString());
        });
    }

    @KafkaListener(topics = DISPATCH_TOPIC)
    public void onMessage(String orderId) { dispatch(orderId); }

    private static Query byId(String id) { return Query.query(Criteria.where("_id").is(id)); }

    /** Unassigned READY orders per online rider. */
    public double surge() {
        long waiting = db.count(Query.query(Criteria.where("status").is(OrderStatus.READY).and("riderId").is(null)), Order.class);
        return (double) waiting / Math.max(1, locations.onlineCount());
    }

    public void dispatch(String orderId) {
        Order o = db.findById(orderId, Order.class);
        if (o == null || o.status != OrderStatus.READY || o.riderId != null) return;
        if (db.exists(Query.query(Criteria.where("orderId").is(orderId).and("status").is("PENDING")), Offer.class)) return;

        db.updateFirst(byId(orderId), Update.update("lastDispatchAt", Instant.now()), Order.class);
        double surge = surge();
        double radius = props.dispatch().radiusKm() * (surge > 1 ? 1.5 : 1);
        Map<String, Double> near = locations.nearest(o.pickupLat, o.pickupLng, radius, 200);
        near.keySet().removeAll(o.triedRiders);
        if (near.isEmpty()) { resetTried(o); return; }

        Map<String, User> riders = db.find(Query.query(Criteria.where("_id").in(near.keySet())), User.class)
                .stream().filter(r -> r.slots.size() < r.capacity)
                .collect(Collectors.toMap(r -> r.id, Function.identity()));
        Set<String> carriedIds = riders.values().stream().flatMap(r -> r.slots.stream()).collect(Collectors.toSet());
        Map<String, Order> carried = db.find(Query.query(Criteria.where("_id").in(carriedIds)), Order.class)
                .stream().collect(Collectors.toMap(c -> c.id, Function.identity()));

        Map<String, Double> scores = new HashMap<>();
        for (User r : riders.values()) {
            List<Order> mine = r.slots.stream().map(carried::get).filter(Objects::nonNull).toList();
            scores.put(r.id, Scoring.score(near.get(r.id), Scoring.batchable(o, mine), surge));
        }
        for (String riderId : scores.keySet().stream().sorted(Comparator.comparingDouble(scores::get)).toList()) {
            if (!reserve(riderId, orderId)) continue;
            offer(o, riderId);
            return;
        }
        resetTried(o);
    }

    /** Everyone nearby has declined by timeout: start the round again on the next sweep. */
    private void resetTried(Order o) {
        if (!o.triedRiders.isEmpty()) db.updateFirst(byId(o.id), new Update().set("triedRiders", List.of()), Order.class);
    }

    boolean reserve(String riderId, String orderId) {
        Query q = new BasicQuery(new Document("_id", riderId)
                .append("slots", new Document("$ne", orderId))
                .append("$expr", new Document("$lt", List.of(new Document("$size", "$slots"), "$capacity"))));
        UpdateResult r = db.updateFirst(q, new Update().push("slots", orderId).set("slotAt", Instant.now()), User.class);
        return r.getModifiedCount() == 1;
    }

    private void freeSlot(String riderId, String orderId) {
        db.updateFirst(byId(riderId), new Update().pull("slots", orderId), User.class);
    }

    private void offer(Order o, String riderId) {
        Offer f = new Offer();
        f.id = UUID.randomUUID().toString(); f.orderId = o.id; f.riderId = riderId; f.status = "PENDING";
        f.createdAt = Instant.now(); f.expiresAt = f.createdAt.plusSeconds(props.dispatch().offerSeconds());
        try {
            db.insert(f);
        } catch (DuplicateKeyException e) { // another worker offered this order first
            freeSlot(riderId, o.id);
            return;
        }
        var claimed = db.updateFirst(Query.query(Criteria.where("_id").is(o.id).and("status").is(OrderStatus.READY)
                .and("riderId").is(null)), Update.update("offerId", f.id), Order.class);
        if (claimed.getModifiedCount() != 1) {
            db.updateFirst(byId(f.id), Update.update("status", "CANCELLED"), Offer.class);
            freeSlot(riderId, o.id);
        }
    }

    public Order accept(String riderId, String offerId) {
        Instant now = Instant.now();
        Offer f = db.findAndModify(Query.query(Criteria.where("_id").is(offerId).and("riderId").is(riderId)
                        .and("status").is("PENDING").and("expiresAt").gt(now)),
                Update.update("status", "ACCEPTED"), Offer.class);
        if (f == null) {
            Offer old = db.findById(offerId, Offer.class);
            if (old == null || !old.riderId.equals(riderId)) throw ApiException.notFound("Offer");
            Order o = db.findById(old.orderId, Order.class);
            if ("ACCEPTED".equals(old.status) && o != null && riderId.equals(o.riderId)) return o; // client retry
            throw ApiException.conflict("OFFER_EXPIRED", "This offer is no longer open");
        }
        Order o = db.findAndModify(Query.query(Criteria.where("_id").is(f.orderId).and("status").is(OrderStatus.READY)
                        .and("riderId").is(null).and("offerId").is(offerId)),
                new Update().set("riderId", riderId).set("assignedAt", now),
                FindAndModifyOptions.options().returnNew(true), Order.class);
        if (o == null) {
            freeSlot(riderId, f.orderId);
            throw ApiException.conflict("OFFER_EXPIRED", "The order is no longer available");
        }
        locations.assign(riderId, o.id);
        tracking.cacheOrder(o);
        tracking.publishStatus(o);
        return o;
    }

    public List<Offer> openOffers(String riderId) {
        return db.find(Query.query(Criteria.where("riderId").is(riderId).and("status").is("PENDING")
                .and("expiresAt").gt(Instant.now())), Offer.class);
    }

    /** Order finished or cancelled: close offers and give the slot back. */
    public void release(Order o) {
        db.updateMulti(Query.query(Criteria.where("orderId").is(o.id).and("status").is("PENDING")),
                Update.update("status", "CANCELLED"), Offer.class);
        db.updateMulti(Query.query(Criteria.where("slots").is(o.id)), new Update().pull("slots", o.id), User.class);
        if (o.riderId != null) locations.unassign(o.riderId, o.id);
    }

    @Scheduled(fixedDelay = 1000)
    public void expireOffers() {
        while (true) {
            Offer f = db.findAndModify(Query.query(Criteria.where("status").is("PENDING").and("expiresAt").lte(Instant.now())),
                    Update.update("status", "EXPIRED"), Offer.class);
            if (f == null) return;
            freeSlot(f.riderId, f.orderId);
            db.updateFirst(byId(f.orderId), new Update().addToSet("triedRiders", f.riderId), Order.class);
            enqueue(f.orderId);
        }
    }

    /** Retries waiting orders (oldest first): covers "no rider yet" and lost queue messages. */
    @Scheduled(fixedDelay = 3000)
    public void reconcile() {
        // only orders not tried in the last 5 s and with no live offer, so that the queue cannot pile up
        List<String> offered = db.findDistinct(Query.query(Criteria.where("status").is("PENDING")),
                "orderId", Offer.class, String.class);
        Query q = Query.query(Criteria.where("status").is(OrderStatus.READY).and("riderId").is(null)
                        .and("_id").nin(offered)
                        .orOperator(Criteria.where("lastDispatchAt").is(null),
                                Criteria.where("lastDispatchAt").lt(Instant.now().minusSeconds(5))))
                .with(Sort.by("readyAt")).limit(500);
        q.fields().include("_id");
        db.find(q, Order.class).forEach(o -> enqueue(o.id));
    }

    /** Frees slots left behind by a crash between two writes. */
    @Scheduled(fixedDelay = 60000)
    public void reclaimOrphanSlots() {
        Query q = Query.query(Criteria.where("slots.0").exists(true).and("slotAt").lt(Instant.now().minusSeconds(120)));
        for (User r : db.find(q, User.class)) {
            for (String orderId : r.slots) {
                Order o = db.findById(orderId, Order.class);
                boolean assigned = o != null && r.id.equals(o.riderId) && !o.status.terminal();
                boolean offered = db.exists(Query.query(Criteria.where("orderId").is(orderId)
                        .and("riderId").is(r.id).and("status").is("PENDING")), Offer.class);
                if (!assigned && !offered) freeSlot(r.id, orderId);
            }
        }
    }
}
