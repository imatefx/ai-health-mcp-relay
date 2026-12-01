# syntax=docker/dockerfile:1
# Build from the repository root:  docker build -f services/mcp-relay/Dockerfile -t mcp-relay .

FROM node:22-alpine AS build
RUN corepack enable
WORKDIR /repo
# Manifests first so dependency layers cache across source changes.
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY packages/relay-core/package.json packages/relay-core/
COPY services/mcp-relay/package.json services/mcp-relay/
RUN pnpm install --frozen-lockfile --filter mcp-relay...
COPY packages/relay-core packages/relay-core
COPY services/mcp-relay services/mcp-relay
RUN pnpm --filter @imatefx/health-mcp-relay-core build \
 && pnpm --filter mcp-relay build \
 && pnpm --filter mcp-relay deploy --prod --legacy /prod

FROM node:22-alpine
ENV NODE_ENV=production \
    PORT=3000 \
    DATA_DIR=/data
WORKDIR /app
COPY --from=build --chown=node:node /prod/package.json ./
COPY --from=build --chown=node:node /prod/node_modules ./node_modules
COPY --from=build --chown=node:node /prod/dist ./dist
COPY --chown=node:node LICENSE ./LICENSE
# DATA_DIR holds the tool manifest, OAuth clients/refresh tokens and the JWT signing key. No health data.
RUN mkdir -p /data && chown node:node /data && chmod 700 /data
USER node
VOLUME ["/data"]
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=3s --start-period=10s \
  CMD wget -qO- "http://127.0.0.1:${PORT}/healthz" >/dev/null || exit 1
CMD ["node", "dist/index.js"]
