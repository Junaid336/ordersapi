package com.fusecode.takehometask.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.fusecode.takehometask.entity.IdempotencyKey;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    // Global lookup by key only (not scoped by tenant)
    Optional<IdempotencyKey> findByKey(String key);
}
