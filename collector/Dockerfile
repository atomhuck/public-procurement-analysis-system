FROM python:3.12.12-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PLAYWRIGHT_BROWSERS_PATH=/ms-playwright
WORKDIR /work
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && playwright install --with-deps --only-shell chromium && rm -rf /var/lib/apt/lists/*
RUN apt-get update && apt-get install -y --no-install-recommends libnss3-tools && rm -rf /var/lib/apt/lists/*
RUN useradd -m -u 10002 worker
COPY . .
USER worker
ENTRYPOINT ["python","-m","src.cli"]
