# Stage 1: Build
# Pinned to -noble: Playwright does not support Ubuntu 26.04 yet.
FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build-dependencies

WORKDIR /build

COPY mvnw .
COPY .mvn .mvn
COPY pom.xml .

# The wrapper retries its distribution download after 1 and 2 seconds only, too short for a Maven Central rate limit.
RUN chmod +x mvnw && for attempt in 1 2 3 4; do ./mvnw --version -q && break; [ "$attempt" = 4 ] && exit 1; sleep $((attempt * 30)); done

RUN ./mvnw org.apache.maven.plugins:maven-dependency-plugin:go-offline -B \
    && ./mvnw org.apache.maven.plugins:maven-dependency-plugin:copy-dependencies -DincludeGroupIds=com.microsoft.playwright \
       -DincludeScope=runtime -DoutputDirectory=/playwright -B

FROM build-dependencies AS build

# The validate phase needs config/ (Checkstyle) and scripts/ (build guards).
COPY config config
COPY scripts scripts
COPY src src
RUN ./mvnw package -DskipTests -B

# Stage 2: Runtime
# Pinned to -noble: Playwright does not support Ubuntu 26.04 yet.
FROM eclipse-temurin:25.0.5.1_2-jre-noble AS browser-runtime

LABEL org.ctc.recovery.version="1"

RUN apt-get update && apt-get install -y --no-install-recommends curl ffmpeg libatomic1 \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd -r ctc && useradd -r -g ctc ctc

RUN --mount=type=bind,source=config/cutout-model.properties,target=/tmp/cutout-model.properties \
    url="$(sed -n 's/^url=//p' /tmp/cutout-model.properties)" \
    && sha="$(sed -n 's/^sha256=//p' /tmp/cutout-model.properties)" \
    && mkdir -p /opt/ctc/models \
    && curl -fsSL --retry 3 -o /opt/ctc/models/cutout.onnx "$url" \
    && echo "$sha  /opt/ctc/models/cutout.onnx" | sha256sum -c - \
    && chmod 0444 /opt/ctc/models/cutout.onnx

WORKDIR /app

# Volume mount points; a fresh named volume inherits this content and ownership.
RUN mkdir -p /app/data/uploads /app/data/site /app/logs && chown -R ctc:ctc /app

ENV PLAYWRIGHT_BROWSERS_PATH=/app/.playwright
RUN --mount=type=bind,from=build-dependencies,source=/playwright,target=/opt/ctc-playwright \
    java -cp '/opt/ctc-playwright/*' com.microsoft.playwright.CLI install --with-deps chromium \
    && rm -rf /var/lib/apt/lists/* \
    && chown -R ctc:ctc /app/.playwright

USER ctc

RUN --mount=type=bind,from=build-dependencies,source=/playwright,target=/opt/ctc-playwright \
    java -cp '/opt/ctc-playwright/*' com.microsoft.playwright.CLI screenshot \
    --browser chromium --timeout 30000 about:blank /tmp/ctc-chromium-smoke.png \
    && test -s /tmp/ctc-chromium-smoke.png && rm /tmp/ctc-chromium-smoke.png

RUN ffmpeg -hide_banner -version >/dev/null && ffprobe -hide_banner -version >/dev/null \
    && test -r /opt/ctc/models/cutout.onnx

FROM browser-runtime AS runtime

COPY --from=build --chown=ctc:ctc /build/target/ctc-manager-*.jar /app/ctc-manager.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "ctc-manager.jar"]
