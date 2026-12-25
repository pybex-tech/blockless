# Builds the image of any one service, from a jar that Maven has already made:
#   ./mvnw -DskipTests package
#   docker build --build-arg SERVICE=work-service -t work-service .
FROM eclipse-temurin:25-jre AS unpack
ARG SERVICE
WORKDIR /unpack
COPY services/${SERVICE}/target/${SERVICE}-*.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --destination app

FROM eclipse-temurin:25-jre
# Security updates since the base image was made. Pebble is a service manager that we don't use
RUN apt-get update && apt-get upgrade --yes && rm -rf /var/lib/apt/lists/* /usr/bin/pebble && \
    useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
# Outside libraries change rarely and our own code often, so most releases only add the small last layers
COPY --from=unpack /unpack/app/dependencies/ ./
COPY --from=unpack /unpack/app/spring-boot-loader/ ./
COPY --from=unpack /unpack/app/snapshot-dependencies/ ./
COPY --from=unpack /unpack/app/application/ ./
USER 10001
# Leaves a quarter of the memory for threads and buffers. If memory runs out, stop, so that Kubernetes starts a new copy
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "app.jar"]
