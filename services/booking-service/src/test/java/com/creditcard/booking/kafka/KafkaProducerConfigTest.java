package com.creditcard.booking.kafka;

import com.creditcard.booking.kafka.event.BookingConfirmedEvent;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaProducerConfigTest {

    @Test
    void producer_isIdempotent_hasNoTypeHeader_andNeverBlocksALongTime() {
        KafkaProducerConfig config = new KafkaProducerConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "sendBlockMs", 3000);

        ProducerFactory<String, BookingConfirmedEvent> factory = config.bookingEventProducerFactory();

        assertThat(factory.getConfigurationProperties())
                .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:9092")
                .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true)
                .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3000)
                .containsEntry(JsonSerializer.ADD_TYPE_INFO_HEADERS, false);
        KafkaTemplate<String, BookingConfirmedEvent> template = config.bookingEventKafkaTemplate();
        assertThat(template).isNotNull();
    }
}
