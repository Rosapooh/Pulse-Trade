# syntax=docker/dockerfile:1.7
# Frontend image: static build served by nginx, which also proxies /api and /ws to the backend.
#   docker build -t ome-frontend frontend

# ---------- build ----------
FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

# ---------- runtime (non-root nginx, listens on 8080) ----------
FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
USER nginx
EXPOSE 8080
# 127.0.0.1, not localhost: in Alpine, localhost resolves to ::1 first and nginx listens on IPv4 only.
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
