ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976
ARG JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb

FROM ${MAVEN_IMAGE} AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -DskipTests compile
COPY src/main src/main
RUN ./mvnw -B -ntp -Dmaven.test.skip=true package

FROM ${JRE_IMAGE}
WORKDIR /app
ARG VERSION=0.4.0-beta.1
ARG VCS_REF=unknown
LABEL org.opencontainers.image.title="AI Capability Platform" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.source="https://github.com/HH112-ux/AI-Capability-Platform" \
      org.opencontainers.image.licenses="MIT"
RUN apt-get update \
    && apt-get upgrade -y --no-install-recommends \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /run/parser \
    && chown 10001:10001 /run/parser \
    && chmod 700 /run/parser
COPY --from=build /workspace/target/ai-capability-platform-*.jar /app/application.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/application.jar"]
