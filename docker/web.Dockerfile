FROM node:22-bookworm-slim AS build
WORKDIR /app/admin
COPY petnest-admin/package*.json ./
RUN npm ci --no-audit --no-fund
COPY petnest-admin/ ./
RUN npm run build
WORKDIR /app/mini
COPY petnest-mini/package*.json ./
RUN npm ci --no-audit --no-fund
COPY petnest-mini/ ./
RUN npm run build:h5
FROM nginx:alpine
COPY docker/nginx-demo.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/admin/dist /srv/admin
COPY --from=build /app/mini/dist/build/h5 /srv/owner

