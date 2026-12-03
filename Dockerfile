
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -B
COPY src ./src
RUN mvn clean package -DskipTests -B

# Not the -alpine tag: it has no linux/arm64 manifest, so the image could not be built on Apple Silicon.
FROM eclipse-temurin:17-jre
WORKDIR /app

RUN groupadd --system vaultpay && useradd --system --gid vaultpay --no-create-home vaultpay
USER vaultpay

COPY --from=build /app/target/*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
