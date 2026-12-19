# Standard Python Runtime Image for Datasheet Cell Logic (ds-runtime-python)
FROM python:3.12-slim

RUN addgroup --system datasheet && adduser --system --ingroup datasheet datasheet \
    && mkdir -p /app /plugins \
    && chown -R datasheet:datasheet /app /plugins

WORKDIR /app

# Mount point for Python plugin modules/artifacts resolved from Git by the Cell Engine
VOLUME ["/plugins"]

COPY --chown=datasheet:datasheet cell_context.py /app/cell_context.py
COPY --chown=datasheet:datasheet worker.py /app/worker.py
COPY --chown=datasheet:datasheet plugins /app/builtin-plugins

ENV DATASHEET_WORKER_HOST=0.0.0.0 \
    DATASHEET_WORKER_PORT=9091 \
    DATASHEET_PLUGIN_DIR=/plugins \
    DATASHEET_BUILTIN_PLUGIN_DIR=/app/builtin-plugins \
    DATASHEET_CELL_ID=local-cell \
    DATASHEET_CELL_API_URL=http://host.docker.internal:8080

USER datasheet

EXPOSE 9091

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python3 -c "import os, urllib.request; urllib.request.urlopen('http://127.0.0.1:' + os.environ.get('DATASHEET_WORKER_PORT', '9091') + '/health', timeout=3)" || exit 1

ENTRYPOINT ["python3", "/app/worker.py"]
