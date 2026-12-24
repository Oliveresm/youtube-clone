FROM eclipse-temurin:17-jdk-noble AS build
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src/main src/main
# The tests need Docker (Testcontainers), so they run outside, with "mvnw verify"
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -Dmaven.test.skip=true package \
    && cp target/youtube-clone-backend-*.jar application.jar \
    && java -Djarmode=tools -jar application.jar extract --layers --destination layers

FROM eclipse-temurin:17-jre-noble
# curl is for the health check
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --user-group --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
# One image layer each, from the least to the most frequently changed. Owned by root: the application cannot change them.
COPY --from=build /build/layers/dependencies/ ./
COPY --from=build /build/layers/spring-boot-loader/ ./
COPY --from=build /build/layers/snapshot-dependencies/ ./
COPY --from=build /build/layers/application/ ./
USER 10001:10001
EXPOSE 8080
# For local runs. ECS ignores it and uses the one of its task definition (docs/architecture.md section 3).
HEALTHCHECK --interval=30s --timeout=5s --retries=3 --start-period=90s \
    CMD curl -f http://localhost:8080/api/actuator/health/liveness || exit 1
# Exec form: Java is PID 1 and receives SIGTERM. Half of the 1 GB is for the heap, the rest for everything else.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "-jar", "application.jar"]
