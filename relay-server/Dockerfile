FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY . .
RUN chmod +x gradlew && ./gradlew :relay-server:installDist --no-daemon -Dorg.gradle.jvmargs="-Xmx1024m -Dfile.encoding=UTF-8"

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=build /app/relay-server/build/install/relay-server/ ./
ENV PORT=8080
ENV JAVA_OPTS="-Xms64m -Xmx320m -XX:+UseG1GC"
EXPOSE 8080
CMD ["./bin/relay-server"]
