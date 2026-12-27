package com.tomato.dispatch;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("offers")
public class Offer {
    @Id public String id;
    public String orderId, riderId;
    public String status; // PENDING, ACCEPTED, EXPIRED, CANCELLED
    public Instant createdAt, expiresAt;
}
