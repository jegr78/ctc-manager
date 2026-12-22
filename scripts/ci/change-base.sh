#!/usr/bin/env bash
# Writes base=<commit of the last release before HEAD>. CI classifies a push against it, so a
# docs-only push after code whose CI was cancelled or failed still runs the complete CI.
set -euo pipefail
shopt -s inherit_errexit

tag=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' --exclude '*-*' HEAD^)
echo "base=$(git rev-parse "${tag}^{commit}")" >> "${GITHUB_OUTPUT:-/dev/stdout}"
