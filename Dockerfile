FROM eclipse-temurin:21-jdk-jammy@sha256:22f88be5b263ffcbe2e2d70eeea13478a6010736146194f0bfb7f68d91d5bbf1 AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw --version
COPY src src
RUN --mount=type=cache,target=/root/.m2/repository ./mvnw -B -ntp clean package

FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f
WORKDIR /app
COPY --from=build /build/target/jackpot-service.jar ./service.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "service.jar"]
