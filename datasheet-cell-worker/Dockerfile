# Standard JVM Runtime Image for Datasheet Cell Logic (ds-runtime-jvm)
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Mount point for plugin JARs resolved from Git by the Cell Engine
VOLUME ["/plugins"]

COPY target/datasheet-cell-worker-*-all.jar /app/cell-worker.jar

ENV DATASHEET_WORKER_PORT=9090 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_CELL_ID=local-cell \
    DATASHEET_CELL_API_URL=http://host.docker.internal:8080

EXPOSE 9090

ENTRYPOINT ["java", "-jar", "/app/cell-worker.jar"]
