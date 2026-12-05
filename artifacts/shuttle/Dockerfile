# 공개 데모 배포용 이미지 (Render 등 Docker를 받는 호스팅)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY .mvn .mvn
COPY pom.xml .
COPY src src
RUN mvn -B -ntp -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/shuttle.jar app.jar
COPY db/schema.sql db/schema.sql
# 스키마는 IF NOT EXISTS라 기동할 때마다 적용해도 안전하다. 빈 DB에서도 바로 뜬다.
ENV SPRING_SQL_INIT_MODE=always \
    SPRING_SQL_INIT_SCHEMA_LOCATIONS=file:/app/db/schema.sql \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
