FROM gradle:8.14-jdk17-alpine AS build
WORKDIR /build
COPY . .
RUN gradle --no-daemon bootJar -x test

FROM eclipse-temurin:17-jre-alpine
RUN addgroup -S campus && adduser -S campus -G campus
WORKDIR /app
COPY --from=build /build/build/libs/*.jar app.jar
USER campus
EXPOSE 8080
ENTRYPOINT ["java","-jar","app.jar"]
