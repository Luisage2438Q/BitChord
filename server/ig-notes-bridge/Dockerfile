FROM node:22-bookworm-slim AS node_src

FROM giof71/librespot:latest
COPY --from=node_src /usr/local/bin/node /usr/local/bin/node

WORKDIR /app
COPY server.mjs start.sh ./
RUN chmod +x /app/start.sh

EXPOSE 8787
ENTRYPOINT ["/app/start.sh"]
