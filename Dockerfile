FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

RUN apk add --no-cache socat

COPY . .

ENV PORT=8080
EXPOSE 8080

CMD ["sh", "-c", "JAR_PATH=$(find /app -name 'twellium.jar' | head -n 1) && echo \"Found JAR: $JAR_PATH\" && socat TCP-LISTEN:8080,bind=0.0.0.0,fork TCP:127.0.0.1:8080 & exec java -jar \"$JAR_PATH\""]
