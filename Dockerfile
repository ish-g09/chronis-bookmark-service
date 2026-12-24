FROM eclipse-temurin:21-jdk AS builder
WORKDIR /workspace
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B
COPY src src
RUN ./mvnw package -DskipTests -B

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN mkdir -p /app/data/blobs
COPY --from=builder /workspace/target/*.jar /app/app.jar
EXPOSE 8080
ENV CHRONIS_STORAGE_DIR=/app/data/blobs
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
