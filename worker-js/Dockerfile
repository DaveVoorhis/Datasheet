# Standard Node.js Runtime Image for Datasheet Cell Logic (ds-runtime-js)
FROM node:22-alpine

WORKDIR /app

# Mount point for JavaScript plugin modules/artifacts resolved from Git by the Cell Engine
VOLUME ["/plugins"]

COPY cell-context.js /app/cell-context.js
COPY worker.js /app/worker.js
COPY plugins /app/builtin-plugins

ENV DATASHEET_WORKER_PORT=9092 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_BUILTIN_PLUGIN_DIR=/app/builtin-plugins \
    DATASHEET_CELL_ID=local-cell \
    DATASHEET_CELL_API_URL=http://host.docker.internal:8080

EXPOSE 9092

ENTRYPOINT ["node", "/app/worker.js"]
