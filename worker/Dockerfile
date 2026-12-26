# Standard JVM Runtime Image for Datasheet Logic (ds-runtime-jvm)
FROM eclipse-temurin:25-jre-alpine

RUN addgroup -S datasheet && adduser -S datasheet -G datasheet \
    && mkdir -p /app /plugins \
    && chown -R datasheet:datasheet /app /plugins

WORKDIR /app

# Mount point for plugin JARs resolved from Git by the Site Engine
VOLUME ["/plugins"]

COPY --chown=datasheet:datasheet target/datasheet-worker-*-all.jar /app/site-worker.jar

ENV DATASHEET_WORKER_HOST=0.0.0.0 \
    DATASHEET_WORKER_PORT=9090 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_SITE_ID=local-site \
    DATASHEET_SITE_API_URL=http://host.docker.internal:8080

USER datasheet

EXPOSE 9090

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1:${DATASHEET_WORKER_PORT}/health > /dev/null || exit 1

ENTRYPOINT ["java", "-jar", "/app/site-worker.jar"]
