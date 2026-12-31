# RepoPilot frontend image: build with Vite, serve static files with nginx and reverse-proxy /api.
# Build context: repository root (frontend sources live in frontend/).
FROM node:22-alpine AS build
WORKDIR /app

COPY frontend/package.json frontend/package-lock.json ./frontend/
RUN cd frontend && npm ci

# frontend/src/styles/tokens.css imports ../../../design-system/repopilot/tokens.css,
# so the build stage mirrors the repository layout under /app.
COPY design-system ./design-system
COPY frontend/ ./frontend
RUN cd frontend && npm run build

FROM nginx:1.27-alpine
COPY docker/frontend/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/frontend/dist /usr/share/nginx/html

EXPOSE 80
