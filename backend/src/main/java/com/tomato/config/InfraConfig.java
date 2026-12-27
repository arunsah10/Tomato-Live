package com.tomato.config;

import com.tomato.auth.User;
import com.tomato.dispatch.Offer;
import com.tomato.order.Order;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@EnableConfigurationProperties(AppProps.class)
public class InfraConfig {
    public static final String DISPATCH_TOPIC = "order.dispatch";

    /** Managed free brokers allow few partitions, so both numbers are settings. */
    @Bean NewTopic dispatchTopic(@Value("${KAFKA_PARTITIONS:12}") int partitions,
                                 @Value("${KAFKA_REPLICAS:1}") short replicas) {
        return TopicBuilder.name(DISPATCH_TOPIC).partitions(partitions).replicas(replicas).build();
    }

    @Bean ApplicationRunner indexes(MongoTemplate db) {
        return args -> {
            db.indexOps(User.class).ensureIndex(new Index().on("email", Direction.ASC).unique().sparse());
            db.indexOps(Order.class).ensureIndex(new Index().on("customerId", Direction.ASC)
                    .on("idempotencyKey", Direction.ASC).unique());
            db.indexOps(Order.class).ensureIndex(new Index().on("status", Direction.ASC).on("readyAt", Direction.ASC));
            db.indexOps(User.class).ensureIndex(new Index().on("role", Direction.ASC).on("lat", Direction.ASC));
            // at most one live offer per order, enforced by the database
            db.indexOps(Offer.class).ensureIndex(new Index().on("orderId", Direction.ASC).unique()
                    .partial(PartialIndexFilter.of(Criteria.where("status").is("PENDING"))));
            db.indexOps(Offer.class).ensureIndex(new Index().on("riderId", Direction.ASC).on("status", Direction.ASC));
        };
    }

    @Bean OpenAPI openApi() {
        return new OpenAPI().info(new Info().title("Tomato Live API").version("1.0"))
                .components(new Components().addSecuritySchemes("bearer", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
