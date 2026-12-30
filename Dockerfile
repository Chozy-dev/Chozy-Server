FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY target/server-0.0.1-SNAPSHOT.jar /app/server.jar
USER 10001:10001
ENTRYPOINT ["java","-XX:MaxRAMPercentage=55","-jar","/app/server.jar"]
