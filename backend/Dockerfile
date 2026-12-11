FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /build/target/workspace-3.0.0.jar workspace.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "workspace.jar"]
