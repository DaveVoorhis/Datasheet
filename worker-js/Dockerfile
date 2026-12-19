# Standard Node.js Runtime Image for Datasheet Cell Logic (ds-runtime-js)
FROM node:22-alpine

RUN mkdir -p /app /plugins && chown -R node:node /app /plugins

WORKDIR /app

# Mount point for JavaScript plugin modules/artifacts resolved from Git by the Cell Engine
VOLUME ["/plugins"]

COPY --chown=node:node cell-context.js /app/cell-context.js
COPY --chown=node:node worker.js /app/worker.js
COPY --chown=node:node plugins /app/builtin-plugins

ENV DATASHEET_WORKER_HOST=0.0.0.0 \
    DATASHEET_WORKER_PORT=9092 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_BUILTIN_PLUGIN_DIR=/app/builtin-plugins \
    DATASHEET_CELL_ID=local-cell \
    DATASHEET_CELL_API_URL=http://host.docker.internal:8080

USER node

EXPOSE 9092

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1:${DATASHEET_WORKER_PORT}/health > /dev/null || exit 1

ENTRYPOINT ["node", "/app/worker.js"]
