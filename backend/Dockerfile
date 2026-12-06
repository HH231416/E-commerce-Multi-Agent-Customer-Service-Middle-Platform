FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2/repository mvn -B -ntp -DskipTests package
COPY Healthcheck.java ./
RUN javac Healthcheck.java

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system support && useradd --system --gid support support && mkdir -p /app/data && chown support:support /app/data
COPY --from=build /workspace/target/support-platform-2.0.0.jar /app/app.jar
COPY --from=build /workspace/Healthcheck.class /app/Healthcheck.class
USER support
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-jar","/app/app.jar"]
