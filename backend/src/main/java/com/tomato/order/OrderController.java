package com.tomato.order;

import com.tomato.auth.Principal;
import com.tomato.tracking.TrackingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    record StatusIn(@NotNull OrderStatus status, @Size(max = 200) String reason) {}

    private final OrderService orders; private final TrackingService tracking;
    public OrderController(OrderService orders, TrackingService tracking) { this.orders = orders; this.tracking = tracking; }

    @PostMapping
    ResponseEntity<?> create(@AuthenticationPrincipal Principal p,
                             @RequestHeader(value = "Idempotency-Key", required = false) String key,
                             @Valid @RequestBody OrderService.Create body) {
        var r = orders.create(p, key, body);
        return ResponseEntity.status(201).header("Idempotent-Replayed", String.valueOf(r.replayed())).body(r.order().view());
    }

    @GetMapping
    List<Map<String, Object>> list(@AuthenticationPrincipal Principal p) { return orders.list(p).stream().map(Order::view).toList(); }

    @GetMapping("/{id}")
    Map<String, Object> get(@AuthenticationPrincipal Principal p, @PathVariable String id) {
        Order o = orders.get(p, id);
        var view = o.view();
        view.put("tracking", tracking.snapshot(o));
        return view;
    }

    @PostMapping("/{id}/status")
    Map<String, Object> status(@AuthenticationPrincipal Principal p, @PathVariable String id, @Valid @RequestBody StatusIn in) {
        return orders.transition(p, id, in.status(), in.reason()).view();
    }

    @GetMapping(value = "/{id}/track", produces = "text/event-stream")
    SseEmitter track(@AuthenticationPrincipal Principal p, @PathVariable String id) {
        return tracking.subscribe(orders.get(p, id));
    }
}
