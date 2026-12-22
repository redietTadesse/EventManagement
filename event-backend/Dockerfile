# Stage 1: Build the jar
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn clean package -DskipTests

# Stage 2: Run the jar
FROM eclipse-temurin:21-jre
WORKDIR /app
# Unprivileged account for the Java process. start-api.sh starts as root only to read
# Render secret files (which only root can read), then switches to this user.
RUN groupadd --system app && useradd --system --gid app --no-create-home --shell /usr/sbin/nologin app
COPY --from=build /app/target/*.jar app.jar
COPY start-api.sh /app/start-api.sh
EXPOSE 8080
ENTRYPOINT ["/bin/sh", "/app/start-api.sh"]
