# S07 event-lifecycle. Build from the repository root: docker build -f services/event-lifecycle/Dockerfile .
# Tests and linters run in the local quality gate, not in the image build.

# maven:3.9-eclipse-temurin-25
FROM maven@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS build
WORKDIR /src
COPY pom.xml ./
COPY config config
COPY build build
COPY common common
COPY infrastructure infrastructure
COPY services services
# Test modules are listed by the root build; only their descriptors are needed here.
COPY tests/architecture/pom.xml tests/architecture/pom.xml
COPY tests/financial-e2e/pom.xml tests/financial-e2e/pom.xml
COPY tests/catalog-e2e/pom.xml tests/catalog-e2e/pom.xml
COPY tests/identity-e2e/pom.xml tests/identity-e2e/pom.xml
RUN --mount=type=cache,target=/root/.m2 \
    mvn --batch-mode --no-transfer-progress --strict-checksums -pl services/event-lifecycle/event-lifecycle-container -am package \
      -DskipTests -Dspotless.check.skip=true -Dcheckstyle.skip=true -Dspotbugs.skip=true \
    && java -Djarmode=tools -jar services/event-lifecycle/event-lifecycle-container/target/ebenyra-event-lifecycle-0.1.0-SNAPSHOT-exec.jar \
      extract --layers --application-filename app.jar --destination /layers

# eclipse-temurin:25-jre-alpine
FROM eclipse-temurin@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89
# The pinned base image predates the fixes of CVE-2026-124709 (OpenSSL) and CVE-2026-140044 (BusyBox).
# A minimum, not an exact version: Alpine keeps only its newest build. Remove this once the pinned
# digest contains the fixes.
RUN apk add --no-cache --upgrade "libcrypto3>=3.5.9-r2" "libssl3>=3.5.9-r2" "openssl>=3.5.9-r2"         "busybox>=1.37.0-r32" "busybox-binsh>=1.37.0-r32" "ssl_client>=1.37.0-r32"     && addgroup -S -g 10001 ebenyra && adduser -S -D -H -u 10001 -G ebenyra ebenyra
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001:10001
EXPOSE 8080 9090
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=5s --timeout=3s --start-period=40s --retries=12 \
  CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:9090/actuator/health/readiness"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
