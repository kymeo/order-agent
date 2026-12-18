#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
WEB_DIR="${ROOT_DIR}/order-agent-web"
STATIC_DIR="${ROOT_DIR}/order-agent-app/src/main/resources/static"

if [ ! -d "${WEB_DIR}" ]; then
  echo "Missing frontend directory: ${WEB_DIR}" >&2
  exit 1
fi

echo "[build-web] Building Vue 3 + TypeScript console in order-agent-web..."
(cd "${WEB_DIR}" && npm run build)

if [ ! -f "${WEB_DIR}/dist/index.html" ]; then
  echo "Build did not produce dist/index.html" >&2
  exit 1
fi

echo "[build-web] Syncing built assets to order-agent-app/src/main/resources/static..."
rm -rf "${STATIC_DIR}"
mkdir -p "${STATIC_DIR}"
cp -R "${WEB_DIR}/dist/." "${STATIC_DIR}/"

echo "[build-web] Done. Static files:"
ls -la "${STATIC_DIR}"
ls -la "${STATIC_DIR}/assets"
