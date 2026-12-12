ARG RUNTIME_IMAGE=runtime

FROM node:22-bookworm-slim AS web
WORKDIR /src/web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM golang:1.25-bookworm AS go
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd/ cmd/
COPY internal/ internal/
COPY skills/ skills/
RUN CGO_ENABLED=0 go build -trimpath -o /resume-server ./cmd/server

FROM debian:bookworm-slim AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates chromium poppler-utils fonts-noto-cjk fonts-liberation \
    libreoffice-writer libreoffice-calc libreoffice-impress \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system resume && useradd --system --gid resume --create-home resume \
 && mkdir -p /app/data && chown resume:resume /app/data
WORKDIR /app

FROM ${RUNTIME_IMAGE} AS app
COPY --link --from=go /resume-server /usr/local/bin/resume-server
COPY --link --from=web /src/web/dist/ /app/web/dist/
USER resume
ENV HTTP_ADDR=0.0.0.0:8080 CHROME_PATH=/usr/bin/chromium CHROME_NO_SANDBOX=true
EXPOSE 8080
ENTRYPOINT ["resume-server"]
