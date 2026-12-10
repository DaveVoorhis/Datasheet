# Standard Python Runtime Image for Datasheet Cell Logic (ds-runtime-python)
FROM python:3.12-slim

WORKDIR /app

# Mount point for Python plugin modules/artifacts resolved from Git by the Cell Engine
VOLUME ["/plugins"]

COPY cell_context.py /app/cell_context.py
COPY worker.py /app/worker.py
COPY plugins /app/builtin-plugins

ENV DATASHEET_WORKER_PORT=9091 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_BUILTIN_PLUGIN_DIR=/app/builtin-plugins \
    DATASHEET_CELL_ID=local-cell \
    DATASHEET_CELL_API_URL=http://host.docker.internal:8080

EXPOSE 9091

ENTRYPOINT ["python3", "/app/worker.py"]
