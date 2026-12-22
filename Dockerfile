# Default Dockerfile builds the API Gateway (use Dockerfile.service for individual services)
FROM maven:3.9-eclipse-temurin-17 AS build

ARG SERVICE=api-gateway
WORKDIR /app

COPY . .
RUN mvn -B -pl ${SERVICE} -am clean package -DskipTests

FROM eclipse-temurin:17-jre

ARG SERVICE=api-gateway
WORKDIR /app

COPY --from=build /app/${SERVICE}/target/quarkus-app/ ./

ENV PORT=8080
EXPOSE 8080

CMD ["java", "-jar", "quarkus-run.jar"]
