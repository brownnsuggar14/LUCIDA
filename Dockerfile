FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

COPY . .

EXPOSE 8080

CMD ["java", "-jar", "twellium.jar"]