package com.fusecode.takehometask.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fusecode.takehometask.dto.*;
import com.fusecode.takehometask.entity.IdempotencyKey;
import com.fusecode.takehometask.entity.Order;
import com.fusecode.takehometask.entity.Outbox;
import com.fusecode.takehometask.exception.ConflictException;
import com.fusecode.takehometask.exception.InvalidTransitionException;
import com.fusecode.takehometask.exception.OrderNotFoundException;
import com.fusecode.takehometask.repository.IdempotencyKeyRepository;
import com.fusecode.takehometask.repository.OrderRepository;
import com.fusecode.takehometask.repository.OutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private final OrderRepository orderRepository;
    private final OutboxRepository outboxRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public OrderResponse createOrder(String tenantId, String idempotencyKey) {
        log.debug("Creating order for tenant: {} with idempotency key: {}", tenantId, idempotencyKey);

        // Check for existing idempotency key (global, not per-tenant)
        var existingKey = idempotencyKeyRepository.findByKey(idempotencyKey);
        if (existingKey.isPresent()) {
            // Key exists - check if it's for the same tenant
            String existingTenantId = existingKey.get().getTenantId();
            if (!existingTenantId.equals(tenantId)) {
                // Same key, different tenant = conflict
                log.warn("Idempotency key conflict: key {} used for different tenant (existing: {}, requested: {})",
                        idempotencyKey, existingTenantId, tenantId);
                throw new ConflictException("Idempotency key already used with different request data");
            }
            
            // Same tenant - return cached response (idempotent)
            log.debug("Idempotency key found for same tenant, returning cached response");
            try {
                return objectMapper.readValue(existingKey.get().getResponseJson(), OrderResponse.class);
            } catch (JsonProcessingException e) {
                throw new RuntimeException("Failed to deserialize cached response", e);
            }
        }

        // Create new order
        Order order = Order.builder()
                .tenantId(tenantId)
                .status(Order.OrderStatus.DRAFT)
                .build();

        order = orderRepository.save(order);
        log.info("Created order: {} for tenant: {}", order.getId(), tenantId);

        OrderResponse response = mapToResponse(order);

        // Store idempotency key
        try {
            IdempotencyKey key = IdempotencyKey.builder()
                    .tenantId(tenantId)
                    .key(idempotencyKey)
                    .responseJson(objectMapper.writeValueAsString(response))
                    .build();
            idempotencyKeyRepository.save(key);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize response for idempotency", e);
        }

        return response;
    }

    @Transactional
    public OrderResponse confirmOrder(String tenantId, UUID orderId, Integer expectedVersion, Integer totalCents) {
        log.debug("Confirming order: {} for tenant: {} with version: {}", orderId, tenantId, expectedVersion);

        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new OrderNotFoundException("Order not found: " + orderId));

        // Check version for optimistic locking
        if (!order.getVersion().equals(expectedVersion)) {
            log.warn("Stale version detected. Expected: {}, Got: {}", order.getVersion(), expectedVersion);
            throw new ConflictException("Stale version. Current version is " + order.getVersion());
        }

        // Check valid transition
        if (order.getStatus() != Order.OrderStatus.DRAFT) {
            throw new InvalidTransitionException("Order must be in DRAFT status to confirm");
        }

        order.setStatus(Order.OrderStatus.CONFIRMED);
        order.setTotalCents(totalCents);

        order = orderRepository.saveAndFlush(order);
        log.info("Confirmed order: {} with total: {}", orderId, totalCents);

        return mapToResponse(order);
    }

    @Transactional
    public OrderResponse closeOrder(String tenantId, UUID orderId, Integer expectedVersion) {
        log.debug("Closing order: {} for tenant: {} with version: {}", orderId, tenantId, expectedVersion);

        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new OrderNotFoundException("Order not found: " + orderId));

        // Check version for optimistic locking
        if (!order.getVersion().equals(expectedVersion)) {
            log.warn("Stale version detected. Expected: {}, Got: {}", order.getVersion(), expectedVersion);
            throw new ConflictException("Stale version. Current version is " + order.getVersion());
        }

        // Check valid transition
        if (order.getStatus() != Order.OrderStatus.CONFIRMED) {
            throw new InvalidTransitionException("Order must be in CONFIRMED status to close");
        }

        order.setStatus(Order.OrderStatus.CLOSED);

        order = orderRepository.saveAndFlush(order);
        log.info("Closed order: {}", orderId);

        // Create outbox event in the same transaction
        try {
            Map<String, Object> payload = Map.of(
                    "orderId", order.getId().toString(),
                    "tenantId", order.getTenantId(),
                    "totalCents", order.getTotalCents(),
                    "closedAt", OffsetDateTime.now().toString()
            );

            Outbox outboxEvent = Outbox.builder()
                    .eventType("orders.closed")
                    .orderId(order.getId())
                    .tenantId(order.getTenantId())
                    .payload(objectMapper.writeValueAsString(payload))
                    .build();

            outboxRepository.save(outboxEvent);
            log.info("Created outbox event for order: {}", orderId);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize outbox payload", e);
        }

        return mapToResponse(order);
    }

    @Transactional(readOnly = true)
    public OrderListResponse listOrders(String tenantId, Integer limit, String cursor) {
        log.info("Listing orders for tenant: {} with limit: {} and cursor: {}", tenantId, limit, cursor);

        int pageSize = limit != null ? limit : 10;
        PageRequest pageRequest = PageRequest.of(0, pageSize);

        List<Order> orders;

        if (cursor != null && !cursor.isEmpty()) {
            CursorData cursorData = decodeCursor(cursor);
            log.info("Decoded cursor - timestamp: {}, id: {}", cursorData.getTimestamp(), cursorData.getId());
            orders = orderRepository.findByTenantIdAfterCursor(
                    tenantId,
                    cursorData.getTimestamp(),
                    cursorData.getId(),
                    pageRequest
            );
            log.info("Found {} orders after cursor", orders.size());
        } else {
            log.info("No cursor provided, fetching first page");
            orders = orderRepository.findByTenantIdOrderByCreatedAtDescIdDesc(tenantId, pageRequest);
            log.info("Found {} orders for first page", orders.size());
        }

        List<OrderResponse> items = orders.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());

        String nextCursor = null;
        if (items.size() == pageSize && !orders.isEmpty()) {
            Order lastOrder = orders.get(orders.size() - 1);
            nextCursor = encodeCursor(lastOrder.getCreatedAt(), lastOrder.getId());
        }

        return OrderListResponse.builder()
                .items(items)
                .nextCursor(nextCursor)
                .build();
    }

    private OrderResponse mapToResponse(Order order) {
        return OrderResponse.builder()
                .id(order.getId())
                .tenantId(order.getTenantId())
                .status(order.getStatus().name().toLowerCase())
                .version(order.getVersion())
                .totalCents(order.getTotalCents())
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                .build();
    }

    private String encodeCursor(OffsetDateTime timestamp, UUID id) {
        try {
            CursorData cursorData = new CursorData(timestamp, id);
            String json = objectMapper.writeValueAsString(cursorData);
            return Base64.getUrlEncoder().encodeToString(json.getBytes());
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to encode cursor", e);
        }
    }

    private CursorData decodeCursor(String cursor) {
        try {
            String json = new String(Base64.getUrlDecoder().decode(cursor));
            return objectMapper.readValue(json, CursorData.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid cursor format", e);
        }
    }
}
