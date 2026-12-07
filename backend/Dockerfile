# syntax=docker/dockerfile:1.7
# Backend image. Build context is the repository root (the parent pom is needed):
#   docker build -f backend/Dockerfile -t ome-backend .

# ---------- build ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# Dependencies first, so they're cached until a pom changes.
COPY pom.xml ./
COPY backend/pom.xml backend/
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -pl backend dependency:go-offline

COPY backend/src backend/src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl backend package -DskipTests -Djacoco.skip=true \
 && java -Djarmode=tools -jar backend/target/backend-0.1.0-SNAPSHOT.jar extract --layers --launcher --destination /extracted

# ---------- runtime ----------
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S ome && adduser -S ome -G ome \
 && mkdir -p /app/logs && chown ome:ome /app/logs
WORKDIR /app

# Spring Boot layers, least to most frequently changing: a code change only replaces the last one.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./

USER ome
EXPOSE 8080
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

# Liveness only: readiness (DB, engine) is reported in /actuator/health for the orchestrator.
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
    CMD wget -qO- http://127.0.0.1:8080/actuator/health/liveness || exit 1

# exec: java becomes PID 1 and receives SIGTERM, so the engine drains its queues on shutdown.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
