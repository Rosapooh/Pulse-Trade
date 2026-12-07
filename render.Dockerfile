# Single-service image for Render (https://render.com): the React build is served by Spring Boot
# itself, so the website, the API and the WebSocket share one origin and one free web service.
# (docker-compose keeps the separate nginx frontend; this file is only for one-service hosting.)
#   docker build -f render.Dockerfile -t pulse-trade .

# ---------- frontend build ----------
FROM node:22-alpine AS web
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# ---------- backend build (with the website as static resources) ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml ./
COPY backend/pom.xml backend/
RUN mvn -B -q -pl backend dependency:go-offline
COPY backend/src backend/src
COPY --from=web /web/dist backend/src/main/resources/static
RUN mvn -B -q -pl backend package -DskipTests -Djacoco.skip=true \
 && java -Djarmode=tools -jar backend/target/backend-0.1.0-SNAPSHOT.jar extract --layers --launcher --destination /extracted

# ---------- runtime ----------
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S ome && adduser -S ome -G ome \
 && mkdir -p /app/logs && chown ome:ome /app/logs
WORKDIR /app
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
COPY deploy/render/start.sh /app/start.sh
USER ome
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k -XX:+ExitOnOutOfMemoryError"
EXPOSE 10000
ENTRYPOINT ["sh", "/app/start.sh"]
