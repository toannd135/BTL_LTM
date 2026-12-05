FROM python:3.12-slim

ARG WITH_CLAMAV=0
RUN if [ "$WITH_CLAMAV" = "1" ]; then \
        apt-get update && apt-get install -y --no-install-recommends clamdscan && rm -rf /var/lib/apt/lists/*; \
    fi

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY *.py ./
COPY routes routes
COPY scripts scripts
COPY templates templates
COPY static static

ENV FTP_ROOT=/ftproot \
    FTP_AUDIT_LOG=/logs/audit.log \
    FTP_QUARANTINE=/quarantine

RUN useradd -r -u 10001 admin && mkdir -p /data /ftproot /logs /quarantine && chown -R admin /data /ftproot /logs /quarantine
USER admin

EXPOSE 8080
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8080"]
