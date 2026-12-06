FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY . .
RUN sh ./gradlew --no-daemon :analyze:installDist

FROM eclipse-temurin:21-jdk
COPY --from=build /build/analyze/build/install/analyze /app
ENV BIND_HOST=0.0.0.0 PORT=8082 DATA_DIR=/data
EXPOSE 8082
ENTRYPOINT ["java", "-cp", "/app/lib/*", "vyshbuild.Analyze"]
