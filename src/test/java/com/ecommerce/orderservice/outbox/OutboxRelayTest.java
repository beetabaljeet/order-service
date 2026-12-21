package com.ecommerce.orderservice.outbox;

import com.ecommerce.orderservice.TestData;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxRelayTest {

    private final OutboxRepository repository = mock(OutboxRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final OutboxRelay relay = new OutboxRelay(repository, kafka, TestData.properties(),
            Clock.fixed(TestData.NOW, ZoneOffset.UTC));

    @Test
    void sendsEventsKeyedByOrderAndMarksThemSent() {
        OutboxEvent event = event();
        when(repository.lockUnpublished(100)).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        assertThat(relay.publishPending()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo("order.created");
        assertThat(sent.getValue().key()).isEqualTo("order-1");
        assertThat(new String(sent.getValue().headers().lastHeader("eventType").value(), StandardCharsets.UTF_8))
                .isEqualTo("OrderCreated");
        assertThat(new String(sent.getValue().headers().lastHeader("X-Correlation-Id").value(), StandardCharsets.UTF_8))
                .isEqualTo("corr-1");
        assertThat(event.getPublishedAt()).isEqualTo(TestData.NOW);
    }

    @Test
    void failedSendLeavesTheEventUnsentForTheNextPoll() {
        OutboxEvent event = event();
        when(repository.lockUnpublished(100)).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        assertThatThrownBy(relay::publishPending).isInstanceOf(IllegalStateException.class);
        assertThat(event.getPublishedAt()).isNull();
    }

    private static OutboxEvent event() {
        return new OutboxEvent(UUID.randomUUID(), "order.created", "order-1", "OrderCreated", "{}", "corr-1", TestData.NOW);
    }
}
