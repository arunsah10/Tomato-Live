package com.tomato.config;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.stereotype.Component;

/** Kafka refuses a trust store location together with certificate text, so drop the location. */
@Component
public class KafkaSslFix implements BeanPostProcessor {
    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        if (bean instanceof KafkaProperties kafka && kafka.getSsl().getTrustStoreCertificates() != null) {
            kafka.getSsl().setTrustStoreLocation(null);
            kafka.getProperties().remove("ssl.truststore.location");
        }
        return bean;
    }
}
