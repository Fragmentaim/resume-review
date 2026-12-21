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
RUN groupadd --system --gid 997 resume && useradd --system --uid 997 --gid resume --create-home resume \
 && apt-get update && apt-get install -y --no-install-recommends openjdk-17-jre-headless ca-certificates chromium poppler-utils fonts-noto-cjk fonts-liberation \
    libreoffice-writer libreoffice-calc libreoffice-impress \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /app/data && chown resume:resume /app/data
WORKDIR /app

FROM ${RUNTIME_IMAGE} AS app
COPY --link --from=server /src/target/dependency/ /app/dependency/
COPY --link --from=server /src/target/resume-1.0.jar /app/resume.jar
COPY --link --from=web /src/web/dist/ /app/web/dist/
USER resume
ENV LANG=C.UTF-8 HTTP_ADDR=0.0.0.0:8080 CHROME_PATH=/usr/bin/chromium CHROME_NO_SANDBOX=true
EXPOSE 8080
ENTRYPOINT ["java", "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8", "-cp", "/app/resume.jar:/app/dependency/*", "cn.byfragments.resume.Application"]
