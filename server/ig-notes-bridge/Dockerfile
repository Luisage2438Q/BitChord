FROM ghcr.io/librespot-org/librespot:latest AS librespot_src

FROM node:22-bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Copy librespot binary from official image (supports /usr/local/bin or /usr/bin layout)
COPY --from=librespot_src /usr/local/bin/librespot /usr/local/bin/librespot

WORKDIR /app
COPY server.mjs start.sh ./
RUN chmod +x /app/start.sh

EXPOSE 8787
CMD ["/app/start.sh"]
