FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY . .
RUN sh ./gradlew --no-daemon :gateway:installDist

FROM eclipse-temurin:21-jre
COPY --from=build /build/gateway/build/install/gateway /app
ENV BIND_HOST=0.0.0.0 PORT=8080 DATA_DIR=/data
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/lib/*", "vyshbuild.Gateway"]
