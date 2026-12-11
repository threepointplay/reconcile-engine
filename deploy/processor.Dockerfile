FROM python:3.12-slim
WORKDIR /app

COPY deploy/processor-requirements.txt requirements.txt
RUN pip install --no-cache-dir --require-hashes -r requirements.txt

COPY src/reconcile_engine /app/src/reconcile_engine
ENV PYTHONPATH=/app/src PYTHONUNBUFFERED=1
USER 10001
EXPOSE 8090
CMD ["waitress-serve", "--listen=0.0.0.0:8090", "--threads=2", "--connection-limit=16", "--channel-timeout=150", "--max-request-body-size=6291456", "--outbuf-overflow=1048576", "reconcile_engine.processor:application"]
