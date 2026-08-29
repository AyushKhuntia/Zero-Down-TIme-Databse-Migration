# ---------------------------------------------------------------------------
# One Dockerfile, two deployments. Pass MODULE to choose which one.
#
#   docker build --build-arg MODULE=order-service-v1 -f docker/Dockerfile .
#
# The build context is the repository root because this is a multi-module Maven
# build: the parent pom and every module have to be present for either JAR to be
# produced. Both images are therefore byte-for-byte reproducible from the same
# source tree, which is what makes "roll back to BLUE" a real option rather than
# a hope.
# ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY . .
RUN mvn -B -DskipTests package

FROM eclipse-temurin:17-jre
ARG MODULE=order-service-v1
WORKDIR /app
COPY --from=build /src/${MODULE}/target/${MODULE}.jar /app/app.jar

ENV JAVA_OPTS="-XX:MaxRAMPercentage=70"
EXPOSE 8081 8082

# exec form via sh so JAVA_OPTS expands, but exec so the JVM is PID 1 and
# receives SIGTERM directly - graceful shutdown depends on it.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
