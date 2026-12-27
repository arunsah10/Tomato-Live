package com.tomato.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.Principal;
import com.tomato.config.AppProps;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderService;
import com.tomato.order.OrderStatus;
import com.tomato.tracking.TrackingService;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Tools read real data with the caller's permissions. With GEMINI_API_KEY set, Gemini (OpenAI-compatible
 * endpoint) chooses the tools and writes the reply, and Grounding checks it. Otherwise, or if that fails,
 * a template answers from the same data.
 */
@Service
public class SupportService {
    private static final String SYSTEM = """
            You are Tomato's delivery support agent. Always call a tool before answering.
            get_order says where an order is, get_delay_reason says why it is late, list_my_orders lists orders.
            State only facts returned by tools. Never invent a status, time, name or reason; if the data does not
            say, tell the customer you do not know. Give times in minutes, never seconds, and never show IDs.
            Reply in the customer's language, warmly, in two or three short sentences without markdown.""";

    private final OrderService orders; private final TrackingService tracking; private final LocationService locations;
    private final ObjectMapper json; private final AppProps props; private final RestClient http;

    public SupportService(OrderService orders, TrackingService tracking, LocationService locations,
                          ObjectMapper json, AppProps props) {
        this.orders = orders; this.tracking = tracking; this.locations = locations; this.json = json; this.props = props;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(20000);
        this.http = RestClient.builder().baseUrl(props.ai().baseUrl()).requestFactory(factory).build();
    }

    public Map<String, Object> ask(Principal p, String question, String orderId, List<Map<String, String>> history) {
        List<Order> mine = orders.list(p);
        Order o = orderId != null && !orderId.isBlank() ? orders.get(p, orderId)
                : mine.stream().filter(x -> !x.status.terminal()).findFirst().orElse(mine.isEmpty() ? null : mine.get(0));
        if (o == null) return Map.of("answer", "I could not find any order on your account.", "source", "rules", "toolCalls", List.of());

        List<String> calls = new ArrayList<>();
        Set<OrderStatus> seen = EnumSet.noneOf(OrderStatus.class);
        String answer = null;
        if (!props.ai().apiKey().isBlank()) {
            try { answer = askModel(p, question, o.id, history, calls, seen); }
            catch (Exception e) { LoggerFactory.getLogger(getClass()).warn("Model call failed: {}", e.toString()); }
        }
        String source = "model";
        if (answer == null || answer.isBlank() || !Grounding.ok(answer, seen)) {
            boolean why = question.toLowerCase().matches("(?s).*(why|late|delay|slow|taking).*");
            calls.add(why ? "get_delay_reason" : "get_order");
            answer = template(facts(p, o.id), why);
            source = "rules";
        }
        return Map.of("answer", answer, "source", source, "toolCalls", calls, "facts", facts(p, o.id));
    }

    Map<String, Object> facts(Principal p, String orderId) {
        Order o = orders.get(p, orderId); // ownership is checked here on every call
        boolean online = o.riderId != null && locations.online(o.riderId);
        var delay = DelayClassifier.classify(o, online, Instant.now());
        var m = new LinkedHashMap<String, Object>();
        m.put("orderId", o.id); m.put("status", o.status.name()); m.put("paymentStatus", o.paymentStatus);
        m.put("items", o.items.stream().map(i -> i.qty() + " x " + i.name()).toList());
        m.put("totalRupees", o.total); m.put("restaurant", o.restaurantName); m.put("distanceKm", o.distanceKm);
        m.put("riderAssigned", o.riderId != null);
        Object seconds = tracking.snapshot(o).get("etaSeconds");
        m.put("etaMinutes", seconds instanceof Integer s ? (Object) Math.max(1, Math.round(s / 60f)) : null);
        m.put("delayReason", delay.reason()); m.put("delayExplanation", delay.explanation()); m.put("minutesLate", delay.minutes());
        m.put("cancelMessage", o.cancelMessage());
        m.put("timeline", o.timeline.stream()
                .map(e -> e.status() + " " + Duration.between(e.at(), Instant.now()).toMinutes() + " minutes ago").toList());
        return m;
    }

    static String template(Map<String, Object> f, boolean why) {
        if (f.get("cancelMessage") instanceof String cancelled) return "Your order is CANCELLED. " + cancelled;
        String from = f.get("restaurant") == null ? "" : " from " + f.get("restaurant");
        String s = "Your order" + from + " is " + f.get("status") + ".";
        if (why) s = (f.get("delayReason").equals("NONE") ? "I do not see a delay. " : f.get("delayExplanation") + " ") + s;
        else if (!f.get("delayReason").equals("NONE")) s += " " + f.get("delayExplanation");
        if (f.get("etaMinutes") != null) s += " It should reach you in about " + f.get("etaMinutes") + " minutes.";
        return s;
    }

    private static Map<String, Object> tool(String name, String description) {
        return Map.of("type", "function", "function", Map.of("name", name, "description", description,
                "parameters", Map.of("type", "object", "properties", Map.of("order_id",
                        Map.of("type", "string", "description", "Leave out for the order the customer is looking at")))));
    }

    private Object run(Principal p, String name, String orderId, Set<OrderStatus> seen) {
        if (name.equals("list_my_orders")) return orders.list(p).stream().limit(5).map(o -> {
            seen.add(o.status);
            return Map.of("order_id", o.id, "status", o.status.name(), "restaurant", String.valueOf(o.restaurantName));
        }).toList();
        Order o = orders.get(p, orderId);
        o.timeline.forEach(e -> seen.add(e.status()));
        Map<String, Object> facts = facts(p, orderId);
        if (!name.equals("get_delay_reason")) return facts;
        var m = new LinkedHashMap<String, Object>();
        for (String k : List.of("status", "delayReason", "delayExplanation", "minutesLate", "etaMinutes", "cancelMessage"))
            m.put(k, facts.get(k));
        return m;
    }

    private String askModel(Principal p, String question, String orderId, List<Map<String, String>> history,
                            List<String> calls, Set<OrderStatus> seen) {
        var tools = List.of(tool("get_order", "Status, items, ETA and timeline of an order"),
                tool("get_delay_reason", "Why an order is late"), tool("list_my_orders", "The customer's recent orders"));
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM));
        messages.addAll(history);
        messages.add(Map.of("role", "user", "content", question));
        for (int turn = 0; turn < 4; turn++) {
            JsonNode res = http.post().uri("/chat/completions")
                    .header("Authorization", "Bearer " + props.ai().apiKey())
                    .header("content-type", "application/json")
                    .body(Map.of("model", props.ai().model(), "messages", messages, "tools", tools))
                    .retrieve().body(JsonNode.class);
            JsonNode message = res.path("choices").path(0).path("message");
            JsonNode toolCalls = message.path("tool_calls");
            if (toolCalls.isEmpty()) return calls.isEmpty() ? null : message.path("content").asText();
            messages.add(message); // echoed unchanged: Gemini needs the thought signature it attached
            for (JsonNode call : toolCalls) {
                String name = call.path("function").path("name").asText();
                calls.add(name);
                Object result;
                try {
                    String wanted = json.readTree(call.path("function").path("arguments").asText("{}")).path("order_id").asText("");
                    result = run(p, name, wanted.isBlank() ? orderId : wanted, seen);
                } catch (Exception e) { result = Map.of("error", "Order not found"); }
                try {
                    messages.add(Map.of("role", "tool", "tool_call_id", call.path("id").asText(),
                            "content", json.writeValueAsString(result)));
                } catch (Exception e) { throw new IllegalStateException(e); }
            }
        }
        return null;
    }
}
