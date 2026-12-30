FROM python:3.12-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HF_HUB_OFFLINE=1 HF_HUB_DISABLE_TELEMETRY=1 \
    TOKENIZERS_PARALLELISM=false OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 E5_DIR=/models
COPY requirements.lock /app/
RUN python -m pip install --no-cache-dir --disable-pip-version-check --only-binary=:all: --no-compile -r requirements.lock \
    && python -m pip check && python -c "import numpy, onnxruntime, tokenizers"
# Веса доступны только после подключения локального каталога оператором.
COPY encoder.py server.py /app/intelligence/
USER 10001:10001
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=3s --start-period=45s --retries=3 \
    CMD ["python", "-c", "from urllib.request import urlopen; urlopen('http://127.0.0.1:8081/health/ready',timeout=2).close()"]
CMD ["python", "-m", "intelligence.server"]
