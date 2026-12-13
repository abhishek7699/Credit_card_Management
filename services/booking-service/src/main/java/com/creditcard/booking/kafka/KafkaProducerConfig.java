package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;

import java.util.HashMap;
import java.util.Map;

/** The producer behind {@link KafkaBookingEventPublisher}. Off when {@code booking.events.enabled=false}. */
@Configuration
@ConditionalOnProperty(name = "booking.events.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaProducerConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    /** How long a send may wait for the broker's metadata before failing, so a down Kafka never stalls a booking. */
    @Value("${booking.events.send-block-ms:3000}")
    private int sendBlockMs;

    @Bean
    public ProducerFactory<String, BookingConfirmedEvent> bookingEventProducerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        // Consumers read the default type, so no class name travels in a header.
        props.put(JsonSerializer.ADD_TYPE_INFO_HEADERS, false);
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, sendBlockMs);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, BookingConfirmedEvent> bookingEventKafkaTemplate() {
        KafkaTemplate<String, BookingConfirmedEvent> template = new KafkaTemplate<>(bookingEventProducerFactory());
        // Each record carries the current trace in its headers.
        template.setObservationEnabled(true);
        return template;
    }
}
