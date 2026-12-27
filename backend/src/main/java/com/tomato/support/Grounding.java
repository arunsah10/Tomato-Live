package com.tomato.support;

import com.tomato.order.OrderStatus;
import java.util.Collection;
import java.util.regex.Pattern;

/** Rejects model text that states a status the order never had. */
public final class Grounding {
    private Grounding() {}
    private static final String LEAD = "\\b(?:has been|have been|has|have|was|is|are|it's|status(?: is)?\\s*:?)\\s+"
            + "(?:already\\s+|now\\s+|just\\s+|currently\\s+)?";
    // clauses that talk about the future or a condition, or deny something, are not claims
    private static final Pattern NOT_A_CLAIM = Pattern.compile("\\b(once|when|until|after|before|if|will|not|yet)\\b|n't",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ON_THE_WAY = Pattern.compile(
            "\\b(out for delivery|(food|order) is on (its|the) way|on (its|the) way to (you|your))\\b", Pattern.CASE_INSENSITIVE);

    public static boolean ok(String answer, Collection<OrderStatus> history) {
        for (String clause : answer.replaceAll("[*`]", "").split("[.!?;,\\n]")) {
            if (NOT_A_CLAIM.matcher(clause).find()) continue;
            if (!history.contains(OrderStatus.PICKED_UP) && ON_THE_WAY.matcher(clause).find()) return false;
            for (OrderStatus s : OrderStatus.values()) {
                if (history.contains(s)) continue;
                String word = s.name().toLowerCase().replace("_", "[ _-]?");
                if (Pattern.compile(LEAD + word + "\\b", Pattern.CASE_INSENSITIVE).matcher(clause).find()) return false;
                if (Pattern.compile("\\b" + s.name() + "\\b").matcher(clause).find()) return false;
            }
        }
        return true;
    }
}
