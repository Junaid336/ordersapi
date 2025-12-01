package com.fusecode.takehometask;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fusecode.takehometask.dto.ConfirmOrderRequest;
import com.fusecode.takehometask.dto.OrderListResponse;
import com.fusecode.takehometask.dto.OrderResponse;
import com.fusecode.takehometask.entity.Order;
import com.fusecode.takehometask.entity.Outbox;
import com.fusecode.takehometask.repository.OrderRepository;
import com.fusecode.takehometask.repository.OutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
class OrdersApiIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("orders_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    private static final String TENANT_ID = "test-tenant";
    private static final String IDEMPOTENCY_KEY_PREFIX = "test-key-";

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        outboxRepository.deleteAll();
        orderRepository.deleteAll();
    }

    @Test
    void testCreateOrder_Success() throws Exception {
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "create-1";

        MvcResult result = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.tenantId").value(TENANT_ID))
                .andExpect(jsonPath("$.status").value("draft"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.totalCents").doesNotExist())
                .andReturn();

        String response = result.getResponse().getContentAsString();
        OrderResponse orderResponse = objectMapper.readValue(response, OrderResponse.class);

        // Verify order was created in database
        Order order = orderRepository.findById(orderResponse.getId()).orElseThrow();
        assertThat(order.getTenantId()).isEqualTo(TENANT_ID);
        assertThat(order.getStatus()).isEqualTo(Order.OrderStatus.DRAFT);
        assertThat(order.getVersion()).isEqualTo(1);
    }

    @Test
    void testIdempotency_SameKeyReturnsCachedResponse() throws Exception {
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "idempotent-1";

        // First request
        MvcResult result1 = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse response1 = objectMapper.readValue(
                result1.getResponse().getContentAsString(),
                OrderResponse.class
        );

        // Second request with same key
        MvcResult result2 = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse response2 = objectMapper.readValue(
                result2.getResponse().getContentAsString(),
                OrderResponse.class
        );

        // Should return the same order ID
        assertThat(response1.getId()).isEqualTo(response2.getId());
        assertThat(response1.getVersion()).isEqualTo(response2.getVersion());

        // Should only create one order in the database
        long count = orderRepository.count();
        assertThat(count).isEqualTo(1);
    }

    @Test
    void testConfirmOrder_WithCorrectVersion_Success() throws Exception {
        // Create an order first
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "confirm-1";
        MvcResult createResult = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse createdOrder = objectMapper.readValue(
                createResult.getResponse().getContentAsString(),
                OrderResponse.class
        );

        // Confirm the order
        ConfirmOrderRequest confirmRequest = ConfirmOrderRequest.builder()
                .totalCents(1234)
                .build();

        mockMvc.perform(patch("/orders/{id}/confirm", createdOrder.getId())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("confirmed"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.totalCents").value(1234));

        // Verify in database
        Order order = orderRepository.findById(createdOrder.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(Order.OrderStatus.CONFIRMED);
        assertThat(order.getVersion()).isEqualTo(2);
        assertThat(order.getTotalCents()).isEqualTo(1234);
    }

    @Test
    void testConfirmOrder_WithStaleVersion_ReturnsConflict() throws Exception {
        // Create an order
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "stale-1";
        MvcResult createResult = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse createdOrder = objectMapper.readValue(
                createResult.getResponse().getContentAsString(),
                OrderResponse.class
        );

        // Try to confirm with wrong version
        ConfirmOrderRequest confirmRequest = ConfirmOrderRequest.builder()
                .totalCents(1234)
                .build();

        mockMvc.perform(patch("/orders/{id}/confirm", createdOrder.getId())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "99")  // Wrong version
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflict"))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void testCloseOrder_CreatesOutboxEvent_InSameTransaction() throws Exception {
        // Create and confirm an order
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "close-1";
        MvcResult createResult = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse createdOrder = objectMapper.readValue(
                createResult.getResponse().getContentAsString(),
                OrderResponse.class
        );

        ConfirmOrderRequest confirmRequest = ConfirmOrderRequest.builder()
                .totalCents(5000)
                .build();

        mockMvc.perform(patch("/orders/{id}/confirm", createdOrder.getId())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isOk());

        // Close the order
        mockMvc.perform(post("/orders/{id}/close", createdOrder.getId())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("closed"))
                .andExpect(jsonPath("$.version").value(3));

        // Verify order is closed
        Order order = orderRepository.findById(createdOrder.getId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(Order.OrderStatus.CLOSED);

        // Verify exactly one outbox event was created
        List<Outbox> outboxEvents = outboxRepository.findAll();
        assertThat(outboxEvents).hasSize(1);

        Outbox outboxEvent = outboxEvents.get(0);
        assertThat(outboxEvent.getEventType()).isEqualTo("orders.closed");
        assertThat(outboxEvent.getOrderId()).isEqualTo(createdOrder.getId());
        assertThat(outboxEvent.getTenantId()).isEqualTo(TENANT_ID);
        assertThat(outboxEvent.getPayload()).contains("orderId");
        assertThat(outboxEvent.getPayload()).contains("totalCents");
        assertThat(outboxEvent.getPublishedAt()).isNull();
    }

    @Test
    void testPagination_NoDuplicates() throws Exception {
        // Create 15 orders
        for (int i = 0; i < 15; i++) {
            mockMvc.perform(post("/orders")
                            .header("X-Tenant-Id", TENANT_ID)
                            .header("Idempotency-Key", IDEMPOTENCY_KEY_PREFIX + "page-" + i))
                    .andExpect(status().isOk());
            // Small delay to ensure different timestamps
            Thread.sleep(10);
        }

        // First page (10 items)
        MvcResult page1Result = mockMvc.perform(get("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(10))
                .andExpect(jsonPath("$.nextCursor").exists())
                .andReturn();

        OrderListResponse page1 = objectMapper.readValue(
                page1Result.getResponse().getContentAsString(),
                OrderListResponse.class
        );

        // Second page (5 items)
        MvcResult page2Result = mockMvc.perform(get("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .param("limit", "10")
                        .param("cursor", page1.getNextCursor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(5))
                .andReturn();

        OrderListResponse page2 = objectMapper.readValue(
                page2Result.getResponse().getContentAsString(),
                OrderListResponse.class
        );

        // Verify no duplicates
        List<String> allIds = page1.getItems().stream()
                .map(o -> o.getId().toString())
                .collect(java.util.stream.Collectors.toList());
        
        page2.getItems().forEach(o -> allIds.add(o.getId().toString()));

        long uniqueCount = allIds.stream().distinct().count();
        assertThat(uniqueCount).isEqualTo(15);
    }

    @Test
    void testMissingTenantHeader_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/orders")
                        .header("Idempotency-Key", "test-key"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("bad_request"));
    }

    @Test
    void testMissingIdempotencyKey_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("bad_request"));
    }

    @Test
    void testOrderNotFound_Returns404() throws Exception {
        mockMvc.perform(patch("/orders/{id}/confirm", java.util.UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                ConfirmOrderRequest.builder().totalCents(100).build()
                        )))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("not_found"));
    }

    @Test
    void testInvalidTransition_ReturnsConflict() throws Exception {
        // Create an order
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "transition-1";
        MvcResult createResult = mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk())
                .andReturn();

        OrderResponse createdOrder = objectMapper.readValue(
                createResult.getResponse().getContentAsString(),
                OrderResponse.class
        );

        // Try to close a DRAFT order (should fail)
        mockMvc.perform(post("/orders/{id}/close", createdOrder.getId())
                        .header("X-Tenant-Id", TENANT_ID)
                        .header("If-Match", "1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflict"))
                .andExpect(jsonPath("$.message").value("Order must be in CONFIRMED status to close"));
    }

    @Test
    void testIdempotency_SameKeyDifferentTenant_ReturnsConflict() throws Exception {
        // First request with tenant t10
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + "cross-tenant-1";
        mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", "t10")
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isOk());

        // Second request with same key but different tenant (t11) should return 409 Conflict
        mockMvc.perform(post("/orders")
                        .header("X-Tenant-Id", "t11")
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflict"))
                .andExpect(jsonPath("$.message").value("Idempotency key already used with different request data"));
    }
}
