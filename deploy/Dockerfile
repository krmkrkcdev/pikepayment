# docker build -f deploy/Dockerfile --build-arg SERVICE=payment-service -t pikepayment/payment-service:dev .
# The jar is built before: ./mvnw package
FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
RUN adduser -D -H -u 10001 app
WORKDIR /app
COPY ${SERVICE}/target/${SERVICE}-*.jar app.jar
USER 10001
# exec form: java is process 1 and receives SIGTERM itself.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
