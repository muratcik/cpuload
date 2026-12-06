# ---- Build stage: Maven + JDK 17 ----
FROM docker.io/library/maven:3-eclipse-temurin-17 AS build
WORKDIR /app

# Download dependencies first so this layer is cached between builds
COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B package -DskipTests

# ---- Runtime stage: slim Java 17 JRE ----
FROM docker.io/library/eclipse-temurin:17-jre
WORKDIR /app

RUN useradd --system --uid 1001 spring
USER 1001

COPY --from=build /app/target/*.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
