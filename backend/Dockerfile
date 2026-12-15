FROM python:3.14-slim AS build
WORKDIR /app
ENV UV_PYTHON_DOWNLOADS=never UV_LINK_MODE=copy
RUN pip install --no-cache-dir uv==0.13.7
COPY pyproject.toml uv.lock ./
RUN uv sync --locked --no-dev --no-install-project
COPY src ./src
RUN uv sync --locked --no-dev --no-editable

FROM python:3.14-slim AS base
WORKDIR /app
ENV PATH="/app/.venv/bin:$PATH" PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
RUN useradd --uid 10001 --create-home ebook && install -d -o ebook -g ebook /data
COPY --from=build /app/.venv /app/.venv
COPY --chmod=0644 alembic.ini /app/alembic.ini
COPY --chown=ebook:ebook migrations /app/migrations
USER ebook
RUN alembic -c /app/alembic.ini heads > /tmp/heads && test -s /tmp/heads && rm /tmp/heads
CMD ["ebook-api"]

FROM base AS worker
USER root
RUN sed -i 's|http://deb.debian.org|https://deb.debian.org|g' /etc/apt/sources.list.d/debian.sources \
    && apt-get update \
    && apt-get install -y --no-install-recommends calibre fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*
ENV QT_QPA_PLATFORM=offscreen
USER ebook
RUN ebook-convert --version && ebook-meta --version
CMD ["ebook-worker"]
