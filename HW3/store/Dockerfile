FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY . .
RUN sh ./gradlew --no-daemon :store:installDist

FROM eclipse-temurin:21-jre
COPY --from=build /build/store/build/install/store /app
ENV BIND_HOST=0.0.0.0 PORT=8081 DATA_DIR=/data
EXPOSE 8081
ENTRYPOINT ["java", "-cp", "/app/lib/*", "vyshbuild.Store"]
