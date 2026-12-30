FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY petnest-server/.mvn/ ./.mvn/
COPY petnest-server/pom.xml ./pom.xml
COPY petnest-server/petnest-framework/pom.xml ./petnest-framework/pom.xml
COPY petnest-server/petnest-system/pom.xml ./petnest-system/pom.xml
COPY petnest-server/petnest-boarding/pom.xml ./petnest-boarding/pom.xml
COPY petnest-server/petnest-admin/pom.xml ./petnest-admin/pom.xml
RUN mvn -s .mvn/settings.xml -B -ntp dependency:go-offline
COPY petnest-server/ .
RUN mvn -s .mvn/settings.xml -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/petnest-admin/target/petnest-admin-0.1.0-SNAPSHOT.jar /app/petnest.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/petnest.jar"]
