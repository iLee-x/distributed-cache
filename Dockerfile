FROM eclipse-temurin:17-jre
WORKDIR /app
RUN mkdir -p /data
COPY target/distributed-cache-1.0.0.jar app.jar

EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=40s --retries=3 \
  CMD curl -f http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]
