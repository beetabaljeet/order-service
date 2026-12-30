package com.ecommerce.orderservice.integration;

import com.ecommerce.orderservice.TestData;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ecommerce.orderservice.client.CartClient;
import com.ecommerce.orderservice.repository.OrderRepository;
import com.ecommerce.orderservice.service.RequestHash;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.outbox.OutboxRepository;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Whole flow against real Postgres, Kafka and Redis. Cart service is replaced by a mock. */
@SpringBootTest(properties = {"app.outbox.poll-interval-ms=100", "spring.flyway.enabled=true"})
@AutoConfigureMockMvc
@Testcontainers
class OrderFlowIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.8.1");

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private OrderRepository orders;
    @Autowired
    private OutboxRepository outbox;
    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;

    @MockitoBean
    private CartClient cartClient;

    private KafkaConsumer<String, String> consumer;
    private final List<ConsumerRecord<String, String>> received = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(cartClient.getCart(any())).thenReturn(TestData.cart());
        consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
        consumer.subscribe(List.of("order.created", "order.confirmed", "order.status-changed"));
    }

    @AfterEach
    void tearDown() {
        consumer.close();
    }

    @Test
    void orderIsPlacedPublishedAndConfirmedByCatalog() throws Exception {
        String customer = "cust-" + UUID.randomUUID();
        UUID orderId = placeOrder(customer, "key-1");

        assertThat(orders.findById(orderId)).get().extracting(o -> o.getStatus()).isEqualTo(OrderStatus.PENDING);

        JsonNode created = awaitEvent("order.created", orderId);
        assertThat(created.get("eventType").asText()).isEqualTo("OrderCreated");
        assertThat(created.get("customerId").asText()).isEqualTo(customer);
        assertThat(created.get("items")).hasSize(2);
        assertThat(created.get("total").decimalValue()).isEqualByComparingTo("16.90");

        // Same Idempotency-Key with the same cart: same order. The cart is read again only to compare it.
        mvc.perform(post("/orders").header("Idempotency-Key", "key-1").with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(orderId.toString()));
        verify(cartClient, times(2)).getCart(any());
        assertThat(orders.findById(orderId).orElseThrow().getRequestHash()).isEqualTo(RequestHash.of(TestData.cart()));

        // Catalog reserves the stock. The event is sent twice, as Kafka may redeliver.
        String reserved = "{\"eventId\":\"res-" + orderId + "\",\"orderId\":\"" + orderId + "\"}";
        kafkaTemplate.send("item.reserved", orderId.toString(), reserved).get();
        kafkaTemplate.send("item.reserved", orderId.toString(), reserved).get();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(orders.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.CONFIRMED));

        JsonNode confirmed = awaitEvent("order.confirmed", orderId);
        assertThat(confirmed.get("customerId").asText()).isEqualTo(customer);
        assertThat(confirmed.get("items").get(0).get("catalogItemId").asText()).isEqualTo("cornflakes");

        // GET reads from the database once, then from Redis.
        mvc.perform(get("/orders/" + orderId).with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(redisTemplate.hasKey("order:" + orderId)).isTrue();

        // Another customer can't see it.
        mvc.perform(get("/orders/" + orderId).with(jwt().jwt(j -> j.subject("someone-else"))))
                .andExpect(status().isNotFound());

        // Only one order.confirmed even though item.reserved came twice.
        Thread.sleep(1000);
        drain();
        long confirmedCount = received.stream()
                .filter(r -> r.topic().equals("order.confirmed") && r.key().equals(orderId.toString())).count();
        assertThat(confirmedCount).isEqualTo(1);
        await().atMost(Duration.ofSeconds(10)).until(() -> outbox.countByPublishedAtIsNull() == 0);
    }

    @Test
    void rejectedOrderIsMarkedRejected() throws Exception {
        String customer = "cust-" + UUID.randomUUID();
        UUID orderId = placeOrder(customer, "key-2");
        awaitEvent("order.created", orderId);

        kafkaTemplate.send("item.rejected", orderId.toString(),
                "{\"eventId\":\"rej-" + orderId + "\",\"orderId\":\"" + orderId + "\",\"reason\":\"weetabix out of stock\"}").get();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(orders.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.REJECTED));
        JsonNode changed = awaitEvent("order.status-changed", orderId);
        assertThat(changed.get("to").asText()).isEqualTo("REJECTED");
        assertThat(changed.get("reason").asText()).isEqualTo("weetabix out of stock");

        mvc.perform(get("/orders/" + orderId).with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectReason").value("weetabix out of stock"));
    }

    @Test
    void cancelClearsTheCacheAndTellsCatalog() throws Exception {
        String customer = "cust-" + UUID.randomUUID();
        UUID orderId = placeOrder(customer, "key-3");
        mvc.perform(get("/orders/" + orderId).with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(jsonPath("$.status").value("PENDING"));

        mvc.perform(patch("/orders/" + orderId + "/status").with(jwt().jwt(j -> j.subject(customer)))
                        .contentType("application/json").content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertThat(redisTemplate.hasKey("order:" + orderId)).isFalse();
        mvc.perform(get("/orders/" + orderId).with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        JsonNode changed = awaitEvent("order.status-changed", orderId);
        assertThat(changed.get("to").asText()).isEqualTo("CANCELLED");

        mvc.perform(get("/orders").with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(orderId.toString()));
    }

    private UUID placeOrder(String customer, String key) throws Exception {
        MvcResult result = mvc.perform(post("/orders").header("Idempotency-Key", key)
                        .with(jwt().jwt(j -> j.subject(customer))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private JsonNode awaitEvent(String topic, UUID orderId) {
        JsonNode[] found = new JsonNode[1];
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            drain();
            for (ConsumerRecord<String, String> r : received) {
                if (r.topic().equals(topic) && orderId.toString().equals(r.key())) {
                    found[0] = objectMapper.readTree(r.value());
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    private void drain() {
        consumer.poll(Duration.ofMillis(300)).forEach(received::add);
    }
}
