FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN sh mvnw -B -q -DskipTests package

FROM eclipse-temurin:21-jre
COPY --from=build /src/demo/target/guarded-search-demo-0.1.0.jar /app.jar
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app.jar"]
