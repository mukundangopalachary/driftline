# Aggregator (plan.md Stage 6, decisions/0034). Build context: ./aggregator
FROM eclipse-temurin:27-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:27-jre
RUN useradd --system --uid 10001 driftline
USER driftline
WORKDIR /app
COPY --from=build /src/build/libs/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
