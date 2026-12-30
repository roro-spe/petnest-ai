FROM node:22-alpine
WORKDIR /app
COPY petnest-iot-simulator/package.json ./
COPY petnest-iot-simulator/config.json petnest-iot-simulator/config.compose.json ./
COPY petnest-iot-simulator/src/ ./src/
COPY petnest-iot-simulator/public/ ./public/
USER node
EXPOSE 4317
CMD ["node", "src/server.mjs"]
