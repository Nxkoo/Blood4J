FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends clang lld libc6-dev \
    && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:22bc7b4896607dfc0d69dab91db54416b94367b81646e77d12054f682866ec9a \
    https://github.com/anomalyco/blood/releases/download/v0.0.23/blood-0.0.23-linux-x86_64.tar.gz /tmp/blood.tar.gz
RUN mkdir -p /opt/blood && tar -xzf /tmp/blood.tar.gz -C /opt/blood && rm /tmp/blood.tar.gz
ENV PATH="/opt/blood:${PATH}"
RUN test "$(blood --version)" = 'blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)'
WORKDIR /work
