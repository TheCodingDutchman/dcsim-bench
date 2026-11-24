FROM eclipse-temurin:21-jdk-noble AS jdk
FROM ghcr.io/astral-sh/uv:0.13.9 AS uv

FROM mcr.microsoft.com/devcontainers/base:ubuntu-24.04

COPY --from=jdk /opt/java/openjdk /opt/java/openjdk
COPY --from=uv /uv /uvx /usr/local/bin/

ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="${JAVA_HOME}/bin:${PATH}"

RUN mkdir -p /home/vscode/.gradle /home/vscode/.m2 \
    && chown vscode:vscode /home/vscode/.gradle /home/vscode/.m2
