# Offline Maven sandbox image for RepoPilot patch validation.
# The container is always run with --network none, --read-only, non-root user and read-only mounts.
# Build: docker build -t repopilot-sandbox-maven:17 -f docker/sandbox/Dockerfile docker/sandbox
FROM maven:3.9-eclipse-temurin-17

RUN apt-get update \
    && apt-get install -y --no-install-recommends git ca-certificates \
    && rm -rf /var/lib/apt/lists/*

USER 1000:1000
WORKDIR /tmp
