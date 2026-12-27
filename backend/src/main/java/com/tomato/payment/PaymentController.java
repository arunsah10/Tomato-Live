package com.tomato.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.Principal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import com.tomato.config.AppProps;
import com.tomato.order.Order;
import com.tomato.order.OrderService;
import com.tomato.order.OrderStatus;
import com.tomato.tracking.TrackingService;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {
    private final MongoTemplate db; private final ObjectMapper json; private final AppProps props;
    private final OrderService orders; private final TrackingService tracking;
    public PaymentController(MongoTemplate db, ObjectMapper json, AppProps props, OrderService orders, TrackingService tracking) {
        this.db = db; this.json = json; this.props = props; this.orders = orders; this.tracking = tracking;
    }

    @PostMapping("/webhook")
    Map<String, Object> webhook(@RequestHeader(value = "X-Signature", required = false) String signature,
                                @RequestBody byte[] body) throws IOException {
        if (!Signatures.valid(props.webhookSecret(), signature, body, Instant.now().getEpochSecond()))
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_SIGNATURE", "Signature is missing, wrong or too old");
        JsonNode event = json.readTree(body);
        String eventId = event.path("id").asText(""), type = event.path("type").asText("");
        if (eventId.isBlank() || type.isBlank()) throw ApiException.bad("id and type are required");
        if (!type.equals("payment.succeeded")) return Map.of("received", true, "ignored", true);

        Query seen = Query.query(Criteria.where("_id").is(eventId));
        if (db.exists(seen, "payment_events")) return Map.of("received", true, "duplicate", true);

        String orderId = event.path("data").path("order_id").asText("");
        Order o = db.findById(orderId, Order.class);
        if (o == null) throw ApiException.notFound("Order");
        JsonNode amount = event.path("data").path("amount");
        if (!amount.isNumber() || Math.abs(amount.asDouble() - o.total) > 0.005)
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_MISMATCH", "Amount does not match the order total");

        // conditional update first: safe to repeat, and a crash before recording the event loses nothing
        String next = o.status == OrderStatus.CANCELLED ? "REFUND_PENDING" : "PAID";
        var changed = db.updateFirst(Query.query(Criteria.where("_id").is(orderId).and("paymentStatus").is("PENDING")),
                new Update().set("paymentStatus", next).set("paidAt", Instant.now()), Order.class);
        try { db.insert(new org.bson.Document("_id", eventId).append("orderId", orderId), "payment_events"); }
        catch (DuplicateKeyException e) { return Map.of("received", true, "duplicate", true); }
        if (changed.getModifiedCount() == 1) tracking.publishStatus(db.findById(orderId, Order.class));
        return Map.of("received", true, "duplicate", false);
    }

    /** Mock provider: signs an event and sends it through the real webhook code. Off unless MOCK_PAYMENTS=true. */
    @PostMapping("/mock/{orderId}")
    Map<String, Object> mock(@AuthenticationPrincipal Principal p, @PathVariable String orderId) throws IOException {
        if (!props.mockPayments()) throw ApiException.notFound("Endpoint");
        p.require(Role.CUSTOMER, Role.ADMIN);
        Order o = orders.get(p, orderId);
        byte[] body = json.writeValueAsBytes(Map.of("id", "evt_" + UUID.randomUUID(), "type", "payment.succeeded",
                "data", Map.of("order_id", o.id, "amount", o.total)));
        long t = Instant.now().getEpochSecond();
        return webhook("t=" + t + ",v1=" + Signatures.sign(props.webhookSecret(), t, body), body);
    }
}
