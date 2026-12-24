FROM rust:1.93-slim-bookworm AS daemon
RUN apt-get update && apt-get install -y --no-install-recommends curl cmake g++ libssl-dev pkg-config patch
WORKDIR /src
ADD --checksum=sha256:da4b039353f3e949582dac0c1716e1df0cf9f074eb96dfd3b226b7ffcd29ab40 https://codeload.github.com/ChesterRa/cccc/tar.gz/5390d6c2b9833c62bc6fc837f1d2da764a0d5fb1 /tmp/cccc.tgz
COPY cccc.patch .
RUN tar xzf /tmp/cccc.tgz --strip-components=1 && rm rust-toolchain.toml && patch -p1 <cccc.patch && mkdir -p web/dist && echo disabled >web/dist/index.html
RUN --mount=type=cache,target=/usr/local/cargo/registry CARGO_INCREMENTAL=0 cargo build --locked -p cccc --bin cccc

FROM node:24-bookworm AS roles
WORKDIR /src
COPY roles sandbox/roles
COPY skills sandbox/skills
COPY team.md prepare-roles.sh sandbox/
RUN mkdir /out && bash sandbox/prepare-roles.sh /out

FROM maven:3.9-eclipse-temurin-17 AS java
WORKDIR /src
COPY pom.xml .
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre
ARG TARGETARCH
RUN case "$TARGETARCH" in \
      arm64) arch=arm64; hash=e939ff4445b9942fe04af0f2892e7052b48c09609b1b340ce7ac47c87db8619f ;; \
      amd64) arch=x64; hash=f329748feb169a1bcddb578f0195af810a1a5287ebf629728464821490b04333 ;; \
      *) exit 1 ;; esac && \
    curl -fsSL "https://registry.npmjs.org/@anthropic-ai/claude-code-linux-$arch/-/claude-code-linux-$arch-2.1.308.tgz" -o /tmp/claude.tgz && \
    echo "$hash  /tmp/claude.tgz" | sha256sum -c && \
    tar xzf /tmp/claude.tgz -C /usr/local/bin --strip-components=1 package/claude && rm /tmp/claude.tgz && \
    mkdir -p /work/draft /work/tmp /work/original /state /bridge
COPY --from=daemon /src/target/debug/cccc /usr/local/bin/cccc
COPY --from=roles /out/roles/ /roles/
COPY --from=java /src/target/sandbox.jar /opt/team/sandbox.jar
COPY --chmod=755 launcher.sh /usr/local/bin/sandbox
ENV LANG=C.UTF-8 HOME=/state CCCC_HOME=/state/cccc
WORKDIR /work
USER 997:997
ENTRYPOINT ["/usr/local/bin/sandbox"]
