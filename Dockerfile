FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONPATH=/app/server

WORKDIR /app/server

COPY server/requirements.txt ./requirements.txt
RUN pip install --no-cache-dir -r requirements.txt \
    && useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin app \
    && mkdir -p /data && chown app:app /data

COPY --chown=root:root server/ ./
RUN rm -f secrets.yml *.db t.py && rm -rf __pycache__ routes/__pycache__
RUN chmod -R a+rX /app/server

USER app
EXPOSE 8767

# proxy headers are only trusted from the cloudflared sidecar network
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8767", "--workers", "1", \
     "--proxy-headers", "--forwarded-allow-ips", "*", "--no-server-header"]
