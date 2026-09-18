FROM gcr.io/distroless/java21-debian12:nonroot
ARG JAR_FILE=target/*.jar
COPY ${JAR_FILE} /app.jar
CMD ["/app.jar"]