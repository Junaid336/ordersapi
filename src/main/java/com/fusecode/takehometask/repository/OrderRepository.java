package com.fusecode.takehometask.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.fusecode.takehometask.entity.Order;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByIdAndTenantId(UUID id, String tenantId);

    @Query("SELECT o FROM Order o WHERE o.tenantId = :tenantId " +
            "ORDER BY o.createdAt DESC, o.id DESC")
    List<Order> findByTenantIdOrderByCreatedAtDescIdDesc(
            @Param("tenantId") String tenantId,
            Pageable pageable);

    @Query("SELECT o FROM Order o WHERE o.tenantId = :tenantId " +
            "AND (o.createdAt < :createdAt OR (o.createdAt = :createdAt AND o.id < :id)) " +
            "ORDER BY o.createdAt DESC, o.id DESC")
    List<Order> findByTenantIdAfterCursor(
            @Param("tenantId") String tenantId,
            @Param("createdAt") OffsetDateTime createdAt,
            @Param("id") UUID id,
            Pageable pageable);
}
