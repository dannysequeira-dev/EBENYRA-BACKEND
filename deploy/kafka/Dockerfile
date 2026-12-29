# The sandbox broker (ADR-028): the official image at a fixed digest with its Alpine packages brought up to date,
# because the published image carries packages with known fixes. No jar of the distribution is changed. The build
# fails when the packages or the jars differ from the locks beside this file; regenerate them on purpose, and review it.
FROM apache/kafka:4.3.2@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7
USER root
COPY packages.lock jars.sha256 /etc/ebenyra/
SHELL ["/bin/ash", "-o", "pipefail", "-c"]
WORKDIR /opt/kafka/libs
RUN apk upgrade --no-cache \
    && apk info -v | LC_ALL=C sort | diff -u /etc/ebenyra/packages.lock - \
    && LC_ALL=C sha256sum -- *.jar | diff -u /etc/ebenyra/jars.sha256 -
WORKDIR /
USER appuser
