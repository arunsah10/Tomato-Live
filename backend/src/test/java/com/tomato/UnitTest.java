package com.tomato;

import static org.junit.jupiter.api.Assertions.*;

import com.tomato.dispatch.Scoring;
import com.tomato.order.OrderStatus;
import com.tomato.payment.Signatures;
import com.tomato.support.Grounding;
import com.tomato.tracking.Eta;
import java.util.List;
import org.junit.jupiter.api.Test;

class UnitTest {
    @Test void onlyLegalTransitions() {
        assertTrue(OrderStatus.PLACED.canMoveTo(OrderStatus.ACCEPTED));
        assertTrue(OrderStatus.READY.canMoveTo(OrderStatus.PICKED_UP));
        assertFalse(OrderStatus.PLACED.canMoveTo(OrderStatus.READY));
        assertFalse(OrderStatus.PICKED_UP.canMoveTo(OrderStatus.CANCELLED));
        for (var s : OrderStatus.values()) assertFalse(OrderStatus.DELIVERED.canMoveTo(s));
    }

    @Test void signatureRejectsForgedTamperedAndStale() {
        byte[] body = "{\"id\":\"e1\"}".getBytes();
        String header = "t=1000,v1=" + Signatures.sign("secret", 1000, body);
        assertTrue(Signatures.valid("secret", header, body, 1010));
        assertFalse(Signatures.valid("other", header, body, 1010));
        assertFalse(Signatures.valid("secret", header, "{}".getBytes(), 1010));
        assertFalse(Signatures.valid("secret", header, body, 2000));
        assertFalse(Signatures.valid("secret", "garbage", body, 1010));
    }

    @Test void etaShrinksAsRiderApproaches() {
        int far = Eta.seconds(true, 0, new double[]{12.90, 77.60}, 12.90, 77.60, 12.95, 77.60);
        int near = Eta.seconds(true, 0, new double[]{12.94, 77.60}, 12.90, 77.60, 12.95, 77.60);
        assertTrue(near < far);
    }

    @Test void surgeFavoursBatching() {
        assertTrue(Scoring.score(1.5, true, 2.0) < Scoring.score(0.1, false, 2.0));
        assertTrue(Scoring.score(1.5, true, 0.5) > Scoring.score(0.1, false, 0.5));
    }

    @Test void batchesOnlyDropsOnTheSameWay() {
        assertTrue(Scoring.detourKm(12.90, 77.60, 12.93, 77.60, 12.96, 77.60) < 0.1);
        assertTrue(Scoring.detourKm(12.90, 77.60, 12.95, 77.60, 12.85, 77.60) > 2);
    }

    @Test void groundingAllowsDenialsAndFuturePlans() {
        var history = List.of(OrderStatus.PLACED, OrderStatus.ACCEPTED);
        assertTrue(Grounding.ok("It has not been picked up yet.", history));
        assertTrue(Grounding.ok("It will be delivered soon.", history));
        assertTrue(Grounding.ok("Once it is picked up, you can follow the rider.", history));
        assertFalse(Grounding.ok("Your food is on its way.", history));
    }

    @Test void groundingRejectsInventedStatus() {
        var history = List.of(OrderStatus.PLACED, OrderStatus.ACCEPTED);
        assertTrue(Grounding.ok("Your order is ACCEPTED.", history));
        assertFalse(Grounding.ok("It has been delivered.", history));
        assertFalse(Grounding.ok("The rider has picked up your food.", history));
    }
}
