package com.tomato.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app")
public record AppProps(String jwtSecret, String adminEmail, String adminPassword, boolean evalEnabled,
                       boolean mockPayments, boolean seedDemo, String webhookSecret, String[] corsOrigins,
                       Dispatch dispatch, RateLimit rateLimit, Ai ai) {
    public record Dispatch(double radiusKm, int offerSeconds) {}
    public record RateLimit(int perMinute, int authPerMinute) {}
    public record Ai(String apiKey, String model, String baseUrl) {}
}
