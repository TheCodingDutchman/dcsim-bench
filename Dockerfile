ARG JDK=eclipse-temurin:21-jdk-noble
ARG JRE=eclipse-temurin:21-jre-noble
ARG UV=ghcr.io/astral-sh/uv:0.13.9

FROM ${UV} AS uv

FROM ${JDK} AS toolchain
RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/*

FROM toolchain AS build
ARG OPENDC_REPOSITORY=https://github.com/Stefan9110/OpenDCS.git
ARG OPENDC_REF=426c1454d8ba787a82a68fd3f7f4c97615948c86
RUN git clone "${OPENDC_REPOSITORY}" /opendc \
    && cd /opendc \
    && git checkout "${OPENDC_REF}" \
    && ./gradlew --no-daemon publishToMavenLocal

ARG OPENDC2_REPOSITORY=https://git.denerds.eu/distsys/opendc.git
ARG OPENDC2_REF=8f5c838ba74baec46ecab0e19cdd760783396b97
RUN git clone "${OPENDC2_REPOSITORY}" /opendc2 \
    && cd /opendc2 \
    && git checkout "${OPENDC2_REF}" \
    && ./gradlew --no-daemon publishToMavenLocal -Pversion=2.0-SNAPSHOT

WORKDIR /dcsim-bench
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY das5 das5
COPY src/main src/main
RUN ./gradlew --no-daemon installDist

FROM ${JRE} AS capsule
RUN java --list-modules | grep -q "^jdk.jfr@"
RUN apt-get update \
    && apt-get install -y --no-install-recommends openssh-client \
    && rm -rf /var/lib/apt/lists/*

COPY --from=uv /uv /usr/local/bin/uv
ENV UV_PROJECT_ENVIRONMENT=/opt/dcsim-lab \
    UV_PYTHON_INSTALL_DIR=/opt/python \
    UV_NO_CACHE=1 \
    UV_COMPILE_BYTECODE=1

WORKDIR /capsule
COPY pyproject.toml uv.lock .python-version ./
COPY src/main/python src/main/python
RUN uv sync --frozen --no-dev

COPY --from=build /dcsim-bench/build/install/dcsim-bench build/install/dcsim-bench
COPY src/test/resources/traces src/test/resources/traces

ENV PATH="/opt/dcsim-lab/bin:${PATH}" \
    DCSIM_BENCH_HOME=/capsule/build/install/dcsim-bench \
    DCSIM_TRACES=/capsule \
    DCSIM_RESULTS=/results \
    MPLCONFIGDIR=/tmp/matplotlib

VOLUME /results
ENTRYPOINT ["dcsim-lab"]
CMD ["--help"]
