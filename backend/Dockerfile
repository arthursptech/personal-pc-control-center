FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN mvn -B package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /build/target/control-center.jar /app/control-center.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/control-center.jar"]
