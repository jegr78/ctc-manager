#!/usr/bin/env bash
# Loads what the later lifecycle phases need, which the compiling job never uses, into the shared cache.
set -euo pipefail

./mvnw --no-transfer-progress -Pe2e,ci-aggregate org.apache.maven.plugins:maven-dependency-plugin:go-offline
# Surefire picks its JUnit provider at run time, so go-offline does not see it.
surefire=$(./mvnw -q org.apache.maven.plugins:maven-help-plugin:evaluate -Dexpression=maven-surefire-plugin.version -DforceStdout)
./mvnw --no-transfer-progress org.apache.maven.plugins:maven-dependency-plugin:get \
  "-Dartifact=org.apache.maven.surefire:surefire-junit-platform:$surefire"
