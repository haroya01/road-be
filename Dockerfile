FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY gradlew build.gradle settings.gradle ./
COPY gradle/ gradle/
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar && \
    cp build/libs/*-SNAPSHOT.jar app.jar && \
    java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
COPY deploy/compose.yaml deploy/Caddyfile deploy/*.sh /bundle/
COPY deploy/site/ /bundle/site/
COPY deploy/timetables/ /bundle/timetables/
USER 10001:10001
ENTRYPOINT ["sh", "/bundle/start.sh"]
