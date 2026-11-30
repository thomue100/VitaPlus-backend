# Bau
FROM maven:3.9-eclipse-temurin-25 AS bau
WORKDIR /bau
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q -DskipTests package

# Laufzeit (Render Free: 512 MB Arbeitsspeicher)
FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 vitaplus
WORKDIR /app
COPY --from=bau /bau/target/vitaplus-backend.jar app.jar
USER vitaplus
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
