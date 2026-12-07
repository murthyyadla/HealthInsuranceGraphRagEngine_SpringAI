# ---- build ----
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew -q --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew -q --no-daemon bootJar && cp build/libs/myhealthinsure-graphrag-engine-*.jar /app.jar

# ---- run ----
FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER app
EXPOSE 8000
# No args: REST API. Maintenance: docker compose run --rm api seed-graph | ingest-handbook | draw-graph
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
