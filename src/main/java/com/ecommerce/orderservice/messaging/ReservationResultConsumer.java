package com.ecommerce.orderservice.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ecommerce.orderservice.service.ReservationResultService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Reads catalog's answers to order.created. */
@Component
public class ReservationResultConsumer {

    private final ReservationResultService handler;
    private final ObjectMapper objectMapper;

    public ReservationResultConsumer(ReservationResultService handler, ObjectMapper objectMapper) {
        this.handler = handler;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "${app.topics.item-reserved:item.reserved}", groupId = "${spring.kafka.consumer.group-id:order-service}")
    public void onItemReserved(ConsumerRecord<String, String> record) {
        JsonNode event = parse(record);
        handler.onItemReserved(text(event, "eventId", record), orderId(event, record), record.topic());
    }

    @KafkaListener(topics = "${app.topics.item-rejected:item.rejected}", groupId = "${spring.kafka.consumer.group-id:order-service}")
    public void onItemRejected(ConsumerRecord<String, String> record) {
        JsonNode event = parse(record);
        String reason = event.hasNonNull("reason") ? event.get("reason").asText() : "Stock could not be reserved";
        handler.onItemRejected(text(event, "eventId", record), orderId(event, record), reason, record.topic());
    }

    private JsonNode parse(ConsumerRecord<String, String> record) {
        try {
            JsonNode node = objectMapper.readTree(record.value());
            if (node == null || !node.isObject()) {
                throw new InvalidEventException("Event on " + record.topic() + " is not a JSON object", null);
            }
            return node;
        } catch (JsonProcessingException e) {
            throw new InvalidEventException("Event on " + record.topic() + " is not valid JSON", e);
        }
    }

    private static String text(JsonNode event, String field, ConsumerRecord<String, String> record) {
        JsonNode value = event.get(field);
        if (value == null || value.asText().isBlank()) {
            throw new InvalidEventException("Event on " + record.topic() + " has no " + field, null);
        }
        return value.asText();
    }

    private static UUID orderId(JsonNode event, ConsumerRecord<String, String> record) {
        String value = text(event, "orderId", record);
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException("Event on " + record.topic() + " has an invalid orderId", e);
        }
    }
}
