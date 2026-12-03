FROM eclipse-temurin:17-jre
WORKDIR /app
COPY target/print-desk-*.jar app.jar
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/app.jar"]