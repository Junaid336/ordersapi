# Multi-stage build for smaller image size
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /app

# Copy source code and pom.xml
COPY pom.xml ./
COPY src ./src
COPY .mvn ./.mvn
COPY mvnw ./

# Make mvnw executable and build (skip tests for Docker build)
RUN chmod +x mvnw && ./mvnw clean package -DskipTests

# Runtime stage
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Copy the jar from builder stage
COPY --from=builder /app/target/*.jar app.jar

# Create non-root user for security
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser

# Expose application port
EXPOSE 8080

# Run the application
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
