# Site Engine Headless / GitOps Container Image
FROM eclipse-temurin:25-jre-alpine

RUN addgroup -S datasheet && adduser -S datasheet -G datasheet \
    && mkdir -p /app /data \
    && chown -R datasheet:datasheet /app /data

WORKDIR /app

VOLUME ["/data"]

COPY --chown=datasheet:datasheet datasheet/target/datasheet-*-all.jar /app/datasheet.jar

ENV DATASHEET_HOST=0.0.0.0 \
    DATASHEET_PORT=8080 \
    DATASHEET_DATA_DIR=/data \
    DATASHEET_CORE_ONLY=true \
    DATASHEET_BOOTSTRAP_DEMO=false \
    DATASHEET_SPLASH=false \
    DATASHEET_OPEN_BROWSER=false \
    DATASHEET_DAEMON=true

USER datasheet

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD wget -qO- http://127.0.0.1:${DATASHEET_PORT}/api/v1/health > /dev/null || exit 1

ENTRYPOINT ["java", "-jar", "/app/datasheet.jar"]
CMD ["--core-only", "--noopen", "--no-splash", "--daemon", "--host", "0.0.0.0", "--port", "8080"]
