ARG RUNTIME_IMAGE=runtime

FROM node:22-bookworm-slim AS web
WORKDIR /src/web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS server
WORKDIR /src
COPY pom.xml ./
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM debian:bookworm-slim AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates chromium fonts-noto-cjk fonts-liberation \
    libreoffice-writer libreoffice-calc libreoffice-impress \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system resume && useradd --system --gid resume --create-home resume \
 && mkdir -p /app/data && chown resume:resume /app/data
WORKDIR /app

FROM eclipse-temurin:17-jre-jammy@sha256:5a08413e590b6e5a47435cd77447bd965c76317a627dcc9b8239a43db5bde096 AS java-runtime

FROM ${RUNTIME_IMAGE} AS app
COPY --link --from=java-runtime /opt/java/openjdk /opt/java/openjdk
COPY --link --from=server /src/target/dependency/ /app/dependency/
COPY --link --from=server /src/target/resume-1.0.jar /app/resume.jar
COPY --link --from=web /src/web/dist/ /app/web/dist/
USER 997:997
ENV LANG=C.UTF-8 SERVER_ADDRESS=0.0.0.0 CHROME_PATH=/usr/bin/chromium CHROME_NO_SANDBOX=true
EXPOSE 8080
ENTRYPOINT ["/opt/java/openjdk/bin/java", "-XX:+StartAttachListener", "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8", "-cp", "/app/resume.jar:/app/dependency/*", "cn.byfragments.resume.Application"]
