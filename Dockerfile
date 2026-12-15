FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

COPY . .

EXPOSE 8080

CMD ["sh", "-c", "JAR_PATH=$(find /app -name 'twellium.jar' | head -n 1) && echo \"Found JAR: $JAR_PATH\" && exec java -jar \"$JAR_PATH\""]
