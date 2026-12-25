# The sandbox broker (ADR-028): the official image at a fixed digest with its Alpine packages brought up to date,
# because the published image carries packages with known fixes. No jar of the distribution is changed.
FROM apache/kafka:4.3.2@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7
USER root
RUN apk upgrade --no-cache
USER appuser
