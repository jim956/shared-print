FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src src
RUN mvn -B package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/print-desk-*.jar app.jar
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/app.jar"]
