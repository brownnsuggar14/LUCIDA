# 1. Use a lightweight Linux image with Java 21 pre-installed
FROM eclipse-temurin:21-jre-alpine

# 2. Set the working directory inside the container
WORKDIR /app

# 3. Copy all files from your LUCID folder into the container
COPY . .

# 4. Fix Windows line endings and grant execute permissions to run.sh
RUN sed -i 's/\r$//' run.sh && chmod +x run.sh

# 5. Expose the default web port
EXPOSE 8080

# 6. Start the application using run.sh
CMD ["./run.sh"]
