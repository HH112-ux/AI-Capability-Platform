FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -DskipTests compile
COPY src/main src/main
RUN ./mvnw -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN mkdir -p /run/parser && chown 10001:10001 /run/parser && chmod 700 /run/parser
COPY --from=build /workspace/target/ai-capability-platform-*.jar /app/application.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/application.jar"]
