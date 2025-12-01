# Orders API

Production-grade RESTful API for order management with idempotent operations, optimistic locking, cursor-based pagination, and transactional outbox pattern.

## Features

- **Idempotent Create** - Prevent duplicate orders using `Idempotency-Key` header
- **Optimistic Locking** - Safe concurrent updates with `If-Match` header and version control
- **Cursor-based Pagination** - Efficient, stable keyset pagination
- **Transactional Outbox** - Reliable event publishing with transactional guarantees
- **Multi-Tenant** - Tenant isolation via `X-Tenant-Id` header
- **Correlation Tracking** - Request tracing with `X-Correlation-Id`
- **OpenAPI Documentation** - Interactive API docs via Swagger UI

## Tech Stack

- Java 21
- Spring Boot 3.4.0
- PostgreSQL 16
- Liquibase (schema migrations)
- JPA/Hibernate (ORM)
- Testcontainers (integration testing)
- SpringDoc OpenAPI (API documentation)
- Lombok

## Prerequisites

- Java 21 or higher
- Maven 3.6+
- Docker & Docker Compose

## Getting Started

### Option 1: Run with Docker Compose (Recommended)

**1. Start the services:**
```powershell
docker-compose up -d
```

This starts:
- PostgreSQL database on port 5432
- Spring Boot application on port 8080

**2. Access the application:**
- API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui.html
- API Docs: http://localhost:8080/api-docs

**3. Stop the services:**
```powershell
docker-compose down
```

### Option 2: Run Locally (Without Docker for App)

**1. Start PostgreSQL:**
```powershell
docker-compose up -d postgres
```

**2. Build and run the application:**
```powershell
.\mvnw clean package
.\mvnw spring-boot:run
```

**3. Access the application:**
- API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui.html

## API Documentation

The API is fully documented using OpenAPI 3.0. Access the interactive Swagger UI at:
```
http://localhost:8080/swagger-ui.html
```

### Quick API Overview

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | /orders | Create a draft order (idempotent) |
| PATCH | /orders/{id}/confirm | Confirm a draft order with total amount |
| POST | /orders/{id}/close | Close a confirmed order and create outbox event |
| GET | /orders | List orders with cursor-based pagination |

### Required Headers

All endpoints require:
- `X-Tenant-Id` - Tenant identifier for data isolation

Create endpoint also requires:
- `Idempotency-Key` - Unique key for idempotent operation

Confirm and close endpoints require:
- `If-Match` - Expected version for optimistic locking

## Running Tests

The project includes comprehensive integration tests using Testcontainers:

```powershell
# Run all tests
.\mvnw test

# Run with coverage
.\mvnw verify
```

**Test scenarios covered:**
- Idempotency - same key returns cached response
- Optimistic locking - stale version returns 409 Conflict
- Transactional outbox - event created atomically with order update
- Pagination - no duplicates or missing items across pages
- Error handling - proper HTTP status codes for various errors

## Architecture Highlights

### Idempotency Pattern
Uses a dedicated table to cache responses for idempotent operations. Same `Idempotency-Key` within 1 hour returns the cached response, preventing duplicate order creation.

### Optimistic Locking
JPA's `@Version` annotation provides automatic optimistic locking. Version is checked and incremented in a single database operation, preventing lost updates.

### Cursor-based Pagination
Uses keyset pagination instead of offset/limit for better performance and stability. Cursor is a Base64-encoded JSON containing timestamp and ID from the last item.

### Transactional Outbox
Events are written to the `outbox` table in the same transaction as the order update. This ensures events are never lost, even if publishing fails. A separate process (not implemented) would poll unpublished events and publish them asynchronously.

### Multi-Tenant Architecture
Single database with tenant isolation via `tenant_id` column. All queries automatically filter by the tenant from the `X-Tenant-Id` header. Simple and cost-effective for moderate tenant counts.

### Correlation ID Tracking
Each request is assigned a correlation ID (provided via header or auto-generated). The ID is:
- Stored in SLF4J MDC (Mapped Diagnostic Context)
- Included in all log messages
- Returned in response header
- Useful for distributed tracing and debugging

## Configuration

Key configuration properties in `application.properties`:

```properties
# Server
server.port=8080

# Database
spring.datasource.url=jdbc:postgresql://localhost:5432/orders_db
spring.datasource.username=postgres
spring.datasource.password=postgres

# JPA
spring.jpa.hibernate.ddl-auto=none
spring.jpa.show-sql=false

# Liquibase
spring.liquibase.enabled=true
spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.xml

# Logging
logging.level.com.fusecode.takehometask=INFO
```

## Development Notes

### Adding New Migrations

Create a new changeset file in `src/main/resources/db/changelog/changes/`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<databaseChangeLog ...>
    <changeSet id="004-your-change" author="your-name">
        <!-- Your changes here -->
    </changeSet>
</databaseChangeLog>
```

Include it in `db.changelog-master.xml`:
```xml
<include file="db/changelog/changes/004-your-change.xml"/>
```

### Test Data

The application includes a Liquibase changeset that inserts 20 sample orders for `tenant-123` when running in development mode. This data is useful for testing the pagination endpoint.

To enable test data, run with the `dev` context:
```powershell
.\mvnw spring-boot:run -Dspring-boot.run.arguments="--spring.liquibase.contexts=dev"
```

Or set in `application.properties`:
```properties
spring.liquibase.contexts=dev
```
