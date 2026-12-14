FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
ARG VCS_REF=unknown
LABEL org.opencontainers.image.revision=$VCS_REF
ENV APP_GIT_COMMIT=$VCS_REF
WORKDIR /app

RUN apk add --no-cache libreoffice-writer font-dejavu
RUN addgroup -S spring && adduser -S spring -G spring
COPY --from=build --chown=spring:spring /workspace/target/*.jar app.jar

USER spring:spring
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
