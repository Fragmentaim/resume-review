FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jre-headless curl \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /state /bridge /work/draft /work/tmp /work/original && chown 10001:10001 /state /bridge && chmod 700 /state
COPY --chmod=755 claude cccc sandbox /usr/local/bin/
COPY dependency /opt/team/dependency
COPY classes /opt/team/classes
COPY roles /roles
ENV LANG=C.UTF-8 HOME=/state CCCC_HOME=/state/cccc
ENV CLAUDE_CODE_ENHANCED_TELEMETRY_BETA=1 \
    OTEL_SERVICE_NAME=resume-review \
    OTEL_TRACES_EXPORTER=otlp \
    OTEL_METRICS_EXPORTER=otlp \
    OTEL_LOGS_EXPORTER=otlp \
    OTEL_EXPORTER_OTLP_ENDPOINT=http://collector:4318 \
    OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf \
    OTEL_EXPORTER_OTLP_LOGS_PROTOCOL=http/json \
    OTEL_LOG_ASSISTANT_RESPONSES=1
WORKDIR /work
USER 10001:10001
ENTRYPOINT ["/usr/local/bin/sandbox"]
