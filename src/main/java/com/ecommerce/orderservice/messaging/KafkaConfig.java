package com.ecommerce.orderservice.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.ecommerce.orderservice.config.AppProperties;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Consumer error handling: a failing record is retried with backoff (1s, 2s, 4s, 8s), then sent to
 * &lt;topic&gt;.DLT so one bad event can't block the partition. Malformed events go to the DLT straight away.
 */
@Configuration
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate);
        ExponentialBackOff backOff = new ExponentialBackOff(1000, 2.0);
        backOff.setMaxElapsedTime(15_000);
        DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) -> {
            log.error("Sending record from {} offset {} to DLT: {}", record.topic(), record.offset(), ex.getMessage());
            recoverer.accept(record, ex);
        }, backOff);
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }

    /** Creates the topics order service publishes, if they don't exist yet (production clusters usually pre-create them). */
    @Bean
    KafkaAdmin.NewTopics orderTopics(AppProperties properties) {
        AppProperties.Topics t = properties.topics();
        return new KafkaAdmin.NewTopics(
                topic(t.orderCreated(), t), topic(t.orderConfirmed(), t), topic(t.orderStatusChanged(), t));
    }

    private static NewTopic topic(String name, AppProperties.Topics t) {
        return TopicBuilder.name(name).partitions(t.partitions()).replicas(t.replicas()).build();
    }
}
