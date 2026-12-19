# Multi-stage build using only relative paths inside the container.
# Stage 1: Build pure-Java engine, bots, React frontend (via frontend-maven-plugin), and Spring Boot fat JAR.
FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /workspace

# Copy Maven descriptors first to maximize Docker layer caching
COPY pom.xml ./
COPY poker-engine/pom.xml poker-engine/pom.xml
COPY poker-bots/pom.xml poker-bots/pom.xml
COPY poker-frontend/pom.xml poker-frontend/pom.xml
COPY poker-backend/pom.xml poker-backend/pom.xml

# Copy source code for all modules
COPY poker-engine/src poker-engine/src
COPY poker-bots/src poker-bots/src
COPY poker-frontend/package.json poker-frontend/index.html poker-frontend/tsconfig.json poker-frontend/vite.config.ts poker-frontend/
COPY poker-frontend/src poker-frontend/src
COPY poker-backend/src poker-backend/src

# Build all modules (including frontend via frontend-maven-plugin) and run automated tests
RUN mvn -B clean package

# Stage 2: Minimal Java 21 runtime image exposing only ONE port
FROM eclipse-temurin:21-jre-alpine AS runtime

WORKDIR /app

RUN addgroup -S poker && adduser -S poker -G poker
COPY --from=builder /workspace/poker-backend/target/poker-backend-1.0.0-SNAPSHOT.jar /app/app.jar

USER poker

ENV PORT=8080
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/api/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
