FROM docker:28-cli
RUN apk add --no-cache bash socat
COPY --chmod=755 systemd/launch-team.sh /usr/local/bin/jianping-launch
COPY --chmod=755 local/serve.sh /usr/local/bin/serve
ENTRYPOINT ["serve"]
