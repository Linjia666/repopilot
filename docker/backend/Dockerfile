# RepoPilot backend image (multi-stage).
# Build context: repository root. Tests are intentionally skipped here because the
# 699-test suite needs a MySQL instance; tests still run locally and in CI.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

COPY pom.xml ./
RUN mvn -B -ntp -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre
ENV TZ=Asia/Shanghai \
    JAVA_TOOL_OPTIONS="-Xmx512m -Duser.timezone=Asia/Shanghai"

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 repopilot \
    && useradd --uid 10001 --gid 10001 --no-create-home --home-dir /app --shell /usr/sbin/nologin repopilot \
    && mkdir -p /app/workspace \
    && chown -R 10001:10001 /app

WORKDIR /app
COPY --from=build /build/target/repopilot-0.0.1-SNAPSHOT.jar /app/app.jar

USER 10001:10001
EXPOSE 8083

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
