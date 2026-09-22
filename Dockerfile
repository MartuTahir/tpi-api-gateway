FROM gcr.io/distroless/java21-debian12:nonroot
WORKDIR /app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ARG JAR_FILE=target/*.jar
COPY ${JAR_FILE} /app/app.jar
EXPOSE 8080 8081
CMD ["/app/app.jar"]
