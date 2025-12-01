package com.fusecode.takehometask.controller;

import com.fusecode.takehometask.dto.ConfirmOrderRequest;
import com.fusecode.takehometask.dto.OrderListResponse;
import com.fusecode.takehometask.dto.OrderResponse;
import com.fusecode.takehometask.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Orders", description = "Orders API with idempotency, optimistic locking, and pagination")
public class OrderController {

    private final OrderService orderService;

    @PostMapping
    @Operation(summary = "Create a new order", 
               description = "Creates a new order in DRAFT status. Idempotent operation using Idempotency-Key header.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Order created or retrieved from cache",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad request"),
            @ApiResponse(responseCode = "409", description = "Conflict - idempotency key reused with different body")
    })
    public ResponseEntity<OrderResponse> createOrder(
            @Parameter(description = "Tenant identifier", required = true) @RequestHeader("X-Tenant-Id") String tenantId,
            @Parameter(description = "Idempotency key", required = true) @RequestHeader("Idempotency-Key") String idempotencyKey) {
        log.info("Create order: tenant={}", tenantId);
        return ResponseEntity.ok(orderService.createOrder(tenantId, idempotencyKey));
    }

    @PatchMapping("/{id}/confirm")
    @Operation(summary = "Confirm an order",
               description = "Confirms a DRAFT order and sets the total. Requires If-Match header for optimistic locking.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Order confirmed",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found"),
            @ApiResponse(responseCode = "409", description = "Conflict - stale version or invalid state"),
            @ApiResponse(responseCode = "412", description = "Precondition failed")
    })
    public ResponseEntity<OrderResponse> confirmOrder(
            @Parameter(description = "Tenant identifier", required = true) @RequestHeader("X-Tenant-Id") String tenantId,
            @Parameter(description = "Expected version", required = true) @RequestHeader("If-Match") String ifMatch,
            @Parameter(description = "Order ID", required = true) @PathVariable UUID id,
            @Valid @RequestBody ConfirmOrderRequest request) {
        log.info("Confirm order: id={}, tenant={}", id, tenantId);
        return ResponseEntity.ok(orderService.confirmOrder(tenantId, id, parseVersion(ifMatch), request.getTotalCents()));
    }

    @PostMapping("/{id}/close")
    @Operation(summary = "Close an order",
               description = "Closes a CONFIRMED order and writes event to outbox. Requires If-Match header for optimistic locking.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Order closed",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found"),
            @ApiResponse(responseCode = "409", description = "Conflict - stale version or invalid state"),
            @ApiResponse(responseCode = "412", description = "Precondition failed")
    })
    public ResponseEntity<OrderResponse> closeOrder(
            @Parameter(description = "Tenant identifier", required = true) @RequestHeader("X-Tenant-Id") String tenantId,
            @Parameter(description = "Expected version", required = true) @RequestHeader("If-Match") String ifMatch,
            @Parameter(description = "Order ID", required = true) @PathVariable UUID id) {
        log.info("Close order: id={}, tenant={}", id, tenantId);
        return ResponseEntity.ok(orderService.closeOrder(tenantId, id, parseVersion(ifMatch)));
    }

    @GetMapping
    @Operation(summary = "List orders with pagination",
               description = "Lists orders for a tenant with cursor-based pagination. Sorted by created_at DESC, id DESC.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Orders retrieved",
                    content = @Content(schema = @Schema(implementation = OrderListResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad request - invalid cursor")
    })
    public ResponseEntity<OrderListResponse> listOrders(
            @Parameter(description = "Tenant identifier", required = true) @RequestHeader("X-Tenant-Id") String tenantId,
            @Parameter(description = "Page size (default: 10)") @RequestParam(defaultValue = "10") Integer limit,
            @Parameter(description = "Pagination cursor") @RequestParam(required = false) String cursor) {
        log.info("List orders: tenant={}, limit={}", tenantId, limit);
        return ResponseEntity.ok(orderService.listOrders(tenantId, limit, cursor));
    }

    private Integer parseVersion(String ifMatch) {
        try {
            return Integer.parseInt(ifMatch.replace("\"", "").trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("If-Match header must contain a valid version number");
        }
    }
}
