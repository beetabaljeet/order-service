package com.ecommerce.orderservice.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ecommerce.orderservice.service.ReservationResultService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ReservationResultConsumerTest {

    private final ReservationResultService handler = mock(ReservationResultService.class);
    private final ReservationResultConsumer listener = new ReservationResultConsumer(handler, new ObjectMapper());

    @Test
    void passesReservedEventsToTheHandler() {
        UUID orderId = UUID.randomUUID();
        listener.onItemReserved(record("item.reserved", "{\"eventId\":\"e1\",\"orderId\":\"" + orderId + "\"}"));

        verify(handler).onItemReserved("e1", orderId, "item.reserved");
    }

    @Test
    void passesTheRejectReason() {
        UUID orderId = UUID.randomUUID();
        listener.onItemRejected(record("item.rejected",
                "{\"eventId\":\"e2\",\"orderId\":\"" + orderId + "\",\"reason\":\"out of stock\"}"));

        verify(handler).onItemRejected("e2", orderId, "out of stock", "item.rejected");
    }

    @Test
    void invalidJsonIsMalformed() {
        assertThatThrownBy(() -> listener.onItemReserved(record("item.reserved", "not json")))
                .isInstanceOf(InvalidEventException.class);
        verifyNoInteractions(handler);
    }

    @Test
    void missingEventIdIsMalformed() {
        assertThatThrownBy(() -> listener.onItemReserved(record("item.reserved", "{\"orderId\":\"" + UUID.randomUUID() + "\"}")))
                .isInstanceOf(InvalidEventException.class);
    }

    @Test
    void badOrderIdIsMalformed() {
        assertThatThrownBy(() -> listener.onItemRejected(record("item.rejected", "{\"eventId\":\"e3\",\"orderId\":\"42\"}")))
                .isInstanceOf(InvalidEventException.class);
    }

    private static ConsumerRecord<String, String> record(String topic, String value) {
        return new ConsumerRecord<>(topic, 0, 0L, "key", value);
    }
}
