#!/bin/sh
set -eu

DATA_DIR="${LIBRESPOT_CACHE_DIR:-/data}"
DEVICE_NAME="${SPOTIFY_DEVICE_NAME:-BitGuapito Cloud}"
CRED_FILE="${DATA_DIR}/credentials.json"

mkdir -p "$DATA_DIR"

if [ -n "${LIBRESPOT_CREDENTIALS_B64:-}" ]; then
  echo "[start] Restoring librespot credentials from LIBRESPOT_CREDENTIALS_B64"
  printf '%s' "$LIBRESPOT_CREDENTIALS_B64" | tr -d '[:space:]' | base64 -d > "$CRED_FILE"
  chmod 600 "$CRED_FILE"
else
  echo "[start] LIBRESPOT_CREDENTIALS_B64 not set; starting webhook only"
fi

if command -v librespot >/dev/null 2>&1 && [ -s "$CRED_FILE" ]; then
  echo "[start] Starting librespot as '${DEVICE_NAME}' (muted pipe -> /dev/null)"
  (
    while true; do
      librespot \
        --name "$DEVICE_NAME" \
        --backend pipe \
        --device /dev/null \
        --cache "$DATA_DIR" \
        --system-cache "$DATA_DIR" \
        --disable-audio-cache \
        --disable-discovery \
        --initial-volume 0 \
        --bitrate 96 \
        || echo "[librespot] exited ($?), restarting in 5s..."
      sleep 5
    done
  ) &
elif [ -s "$CRED_FILE" ]; then
  echo "[start] librespot binary not found; starting webhook only"
fi

exec node /app/server.mjs
