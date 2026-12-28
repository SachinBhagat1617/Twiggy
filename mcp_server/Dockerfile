# syntax=docker/dockerfile:1

FROM node:24-bookworm-slim AS frontend
WORKDIR /build/Frontend

COPY Frontend/package.json Frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY Frontend/ ./
RUN npm run build

FROM python:3.13-slim-bookworm AS runtime
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1
WORKDIR /app/mcp_server

COPY mcp_server/requirements.txt ./
RUN python -m pip install --no-cache-dir -r requirements.txt
COPY mcp_server/main.py ./
COPY mcp_server/twiggy_mcp/ ./twiggy_mcp/
COPY --from=frontend /build/Frontend/dist/ /app/Frontend/dist/

RUN groupadd --gid 10001 genie && useradd --uid 10001 --gid genie --create-home genie
USER genie
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
