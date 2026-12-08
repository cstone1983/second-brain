FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN apt-get update && apt-get install -y --no-install-recommends poppler-utils curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY api/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r /app/requirements.txt
COPY api/homebrain_api /app/homebrain_api
COPY db/migrations /app/db/migrations
ENV HOMEBRAIN_MIGRATIONS_DIR=/app/db/migrations HOMEBRAIN_FILES_DIR=/srv/homebrain/files
RUN useradd --system --uid 10001 --home /app homebrain
USER 10001
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --retries=3 CMD curl -fsS http://127.0.0.1:8080/health >/dev/null || exit 1
CMD ["uvicorn", "homebrain_api.main:app", "--host", "0.0.0.0", "--port", "8080", "--proxy-headers", "--forwarded-allow-ips", "*"]
