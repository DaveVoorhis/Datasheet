# Site Engine Headless / GitOps Container Image
FROM maven:3.9-eclipse-temurin-25-alpine AS builder

WORKDIR /build

COPY pom.xml THIRD-PARTY-NOTICES.txt ./
COPY licenses ./licenses
COPY sdk/pom.xml ./sdk/pom.xml
COPY worker/pom.xml ./worker/pom.xml
COPY datasheet/pom.xml ./datasheet/pom.xml

COPY sdk/src ./sdk/src
COPY worker/src ./worker/src
COPY worker-python/worker.py worker-python/site_context.py ./worker-python/
COPY worker-js/worker.js worker-js/site-context.js ./worker-js/
COPY datasheet/src ./datasheet/src

# install (not package) so maven-dependency-plugin can resolve datasheet-sdk and datasheet-worker from local .m2
RUN mvn -B -DskipTests install

FROM eclipse-temurin:25-jdk-alpine

RUN addgroup -S datasheet && adduser -S datasheet -G datasheet \
    && mkdir -p /app /data \
    && chown -R datasheet:datasheet /app /data

WORKDIR /app

VOLUME ["/data"]

COPY --from=builder --chown=datasheet:datasheet /build/datasheet/target/datasheet-*-all.jar /app/datasheet.jar

ENV DATASHEET_HOST=0.0.0.0 \
    DATASHEET_PORT=8080 \
    DATASHEET_DATA_DIR=/data \
    DATASHEET_CORE_ONLY=true \
    DATASHEET_BOOTSTRAP_DEMO=false \
    DATASHEET_SPLASH=false \
    DATASHEET_OPEN_BROWSER=false \
    DATASHEET_DAEMON=true \
    DATASHEET_LOCAL_WORKERS=false

USER datasheet

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD wget -qO- http://127.0.0.1:${DATASHEET_PORT}/api/v1/health > /dev/null || exit 1

ENTRYPOINT ["java", "-jar", "/app/datasheet.jar"]
CMD ["--core-only", "--noopen", "--no-splash", "--daemon", "--host", "0.0.0.0", "--port", "8080"]
