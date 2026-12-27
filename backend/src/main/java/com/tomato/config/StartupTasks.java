package com.tomato.config;

import com.tomato.auth.AuthController;
import com.tomato.auth.Role;
import com.tomato.auth.User;
import com.tomato.location.LocationService;
import com.tomato.order.Order;
import com.tomato.order.OrderStatus;
import com.tomato.tracking.TrackingService;
import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class StartupTasks {
    /** Redis may have been restarted: rebuild what it derives from MongoDB. */
    @Bean ApplicationRunner rebuildRedis(MongoTemplate db, LocationService locations, TrackingService tracking) {
        return args -> db.find(Query.query(Criteria.where("status")
                        .nin(OrderStatus.DELIVERED, OrderStatus.CANCELLED)), Order.class)
                .forEach(o -> {
                    tracking.cacheOrder(o);
                    if (o.riderId != null) locations.assign(o.riderId, o.id);
                });
    }

    /** The test logins listed in the README. */
    @Bean ApplicationRunner demoAccounts(MongoTemplate db, PasswordEncoder encoder, AppProps props) {
        return args -> {
            if (!props.seedDemo()) return;
            seed(db, encoder, Role.CUSTOMER, "customer@demo.tomato", "Demo Customer", 12.9716, 77.5946, "MG Road, Bengaluru");
            seed(db, encoder, Role.RESTAURANT, "kitchen@demo.tomato", "Demo Kitchen", 12.9784, 77.6408, "Indiranagar, Bengaluru");
            seed(db, encoder, Role.RIDER, "rider@demo.tomato", "Demo Rider", 12.9765, 77.6300, "Domlur, Bengaluru");
        };
    }

    private static void seed(MongoTemplate db, PasswordEncoder encoder, Role role, String email, String name,
                             double lat, double lng, String address) {
        if (db.exists(Query.query(Criteria.where("email").is(email)), User.class)) return;
        User u = new User();
        u.id = UUID.randomUUID().toString(); u.role = role; u.email = email; u.name = name;
        u.lat = lat; u.lng = lng; u.address = address;
        u.passwordHash = encoder.encode("demo12345");
        if (role == Role.RIDER) u.capacity = 2;
        if (role == Role.RESTAURANT) u.menu = AuthController.DEFAULT_MENU;
        db.insert(u);
    }
}
