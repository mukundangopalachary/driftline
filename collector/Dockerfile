# Driftline collector (decisions/0023). Runs `python -m driftline_collector run` as a non-root user.
FROM ghcr.io/astral-sh/uv:0.13.9 AS uv

FROM python:3.15-slim AS build
COPY --from=uv /uv /usr/local/bin/uv
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never
WORKDIR /app
# Dependencies first, so code changes do not reinstall them.
COPY pyproject.toml uv.lock ./
RUN uv sync --locked --no-dev --no-install-project
COPY src ./src
RUN uv sync --locked --no-dev

FROM python:3.15-slim
RUN useradd --system --uid 10001 --no-create-home collector
WORKDIR /app
COPY --from=build /app/.venv /app/.venv
COPY --from=build /app/src /app/src
COPY sources.yml /app/sources.yml
ENV PATH=/app/.venv/bin:$PATH \
    PYTHONUNBUFFERED=1 \
    SOURCES_FILE=/app/sources.yml
USER collector
ENTRYPOINT ["python", "-m", "driftline_collector"]
CMD ["run"]
