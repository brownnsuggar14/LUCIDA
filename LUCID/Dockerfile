# 1. Use a lightweight Linux image with Java 21 pre-installed
FROM eclipse-temurin:21-jre-alpine

# 2. Set the working directory inside the container
WORKDIR /app

# 3. Copy all files from your LUCID folder into the container
COPY . .

# 4. Ensure the Linux 'run' script has execute permissions
# (and fix Windows line endings in case it was edited on Windows)
RUN sed -i 's/\r$//' run && chmod +x run

# 5. Expose the default web port (change 8080 if your README lists a different port)
EXPOSE 8080

# 6. Start the application using your existing run script
CMD ["./run"]