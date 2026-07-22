#!/usr/bin/env bash
# Stdio wrapper for MCP hosts (Claude Desktop, Cursor, etc.).
# Usage: point the MCP server command at this script.
set -euo pipefail
cd "$(dirname "$0")/.."
IMAGE="${PINK_TOFU_IMAGE:-pink-tofu:local}"
VOLUME="${PINK_TOFU_VOLUME:-pink-tofu-vault}"

if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
  docker build -t "$IMAGE" .
fi

exec docker run --rm -i \
  -e PINK_TOFU_VAULT=/vault \
  -e JAVA_TOOL_OPTIONS="-Djava.awt.headless=true" \
  -v "${VOLUME}:/vault" \
  "$IMAGE"
