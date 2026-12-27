package com.tomato.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("users")
public class User {
    @Id public String id;
    public Role role;
    public String email, passwordHash, name;
    public double lat, lng;
    public String address;
    /** Restaurants only. */
    public List<MenuItem> menu = new ArrayList<>();
    public record MenuItem(String name, double price) {}
    /** Riders only: max orders carried, and the order ids holding a slot (offered or assigned). */
    public int capacity;
    public List<String> slots = new ArrayList<>();
    public Instant slotAt;
}
