FROM ubuntu:24.04
RUN mkdir /state /bridge /work && chown 10001:10001 /state /bridge && chmod 700 /state
COPY --chmod=755 claude cccc sandbox /usr/local/bin/
COPY roles /roles
ENV HOME=/state CCCC_HOME=/state/cccc MODEL_NAME=deepseek-flash
WORKDIR /work
USER 10001:10001
ENTRYPOINT ["/usr/local/bin/sandbox"]
