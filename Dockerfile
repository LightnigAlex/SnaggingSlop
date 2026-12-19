# ---- build
FROM node:24-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY tsconfig*.json ./
COPY src ./src
COPY public ./public
RUN npm run build && npm prune --omit=dev

# ---- runtime
FROM node:24-slim
ENV NODE_ENV=production \
    PORT=3000 \
    DB_DIR=/data/db \
    PHOTOS_DIR=/data/photos \
    PUBLIC_DIR=/app/public \
    TZ=Europe/London
WORKDIR /app
COPY --from=build /app/package.json ./
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY --from=build /app/public ./public
# 568 = TrueNAS SCALE "apps" user/group
RUN mkdir -p /data/db /data/photos && chown -R 568:568 /data
USER 568:568
VOLUME ["/data/db", "/data/photos"]
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s \
  CMD node -e "fetch('http://127.0.0.1:'+(process.env.PORT||3000)+'/api/health').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))"
CMD ["node", "--disable-warning=ExperimentalWarning", "dist/server/index.js"]
