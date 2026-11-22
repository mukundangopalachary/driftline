# Scan service (plan.md Stage 4). Build context: the repo root (it needs scripts/build-tree-sitter.sh).
# Java 27 to match the Gradle toolchain. tree-sitter's native libraries are built from pinned sources (decisions/0027).
FROM eclipse-temurin:27-jdk AS native
RUN apt-get update \
 && apt-get install -y --no-install-recommends gcc libc6-dev curl ca-certificates \
 && rm -rf /var/lib/apt/lists/*
COPY scripts/build-tree-sitter.sh /build/scripts/build-tree-sitter.sh
RUN /build/scripts/build-tree-sitter.sh /native

FROM eclipse-temurin:27-jdk AS build
WORKDIR /src
COPY scan/gradlew scan/settings.gradle scan/build.gradle ./
COPY scan/gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY scan/src src
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:27-jre
RUN useradd --system --uid 10001 driftline && mkdir -p /work && chown driftline /work
USER driftline
WORKDIR /app
COPY --from=native /native /app/native
COPY --from=build /src/build/libs/*.jar app.jar
ENV SCAN_WORK_DIR=/work
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-Djava.library.path=/app/native", \
  "-Ddriftline.tree-sitter.dir=/app/native", "-jar", "app.jar"]
