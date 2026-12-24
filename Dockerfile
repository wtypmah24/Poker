# Stage 1: Build
FROM debian:trixie-slim AS builder

WORKDIR /workspace

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       maven \
       openjdk-21-jdk \
       ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Copy Maven descriptors first to maximize Docker layer caching
COPY pom.xml ./
COPY poker-engine/pom.xml poker-engine/pom.xml
COPY poker-bots/pom.xml poker-bots/pom.xml
COPY poker-frontend/pom.xml poker-frontend/pom.xml
COPY poker-backend/pom.xml poker-backend/pom.xml

# Copy source code for all modules
COPY poker-engine/src poker-engine/src
COPY poker-bots/src poker-bots/src
COPY poker-frontend/package.json poker-frontend/package-lock.json poker-frontend/index.html poker-frontend/tsconfig.json poker-frontend/vite.config.ts poker-frontend/
COPY poker-frontend/src poker-frontend/src
COPY poker-backend/src poker-backend/src

# Build all modules (добавьте -DskipTests, если сборка на Raspberry Pi идет долго)
RUN mvn -B clean package -DskipTests

# Stage 2: Runtime
FROM debian:trixie-slim AS runtime

WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       openjdk-21-jre-headless \
       ca-certificates \
       wget \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd -r poker && useradd -r -g poker poker \
    && mkdir -p /app/models && chown -R poker:poker /app

COPY --from=builder --chown=poker:poker /workspace/poker-backend/target/poker-backend-1.0.0-SNAPSHOT.jar /app/app.jar
COPY --chown=poker:poker models/ /app/models/

USER poker

ENV PORT=8080
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/api/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]