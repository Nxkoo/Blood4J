FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends clang lld libc6-dev \
    && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:1ed9c1a22f26a5de04901a0cd2ac4e5dc86fc74dc1151231d30cc01f88a1b9c8 \
    https://github.com/anomalyco/blood/releases/download/v0.0.19/blood-0.0.19-linux-x86_64.tar.gz /tmp/blood.tar.gz
RUN mkdir -p /opt/blood && tar -xzf /tmp/blood.tar.gz -C /opt/blood && rm /tmp/blood.tar.gz
ENV PATH="/opt/blood:${PATH}"
RUN blood --version
WORKDIR /work
