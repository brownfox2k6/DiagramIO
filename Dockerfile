# ---- Giai đoạn 1: build ra file jar ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

# Copy pom.xml trước để Docker cache phần tải thư viện; sửa code không phải tải lại
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
# Test chạy riêng bằng "mvn test" (test CSDL dùng Testcontainers, cần Docker nên không chạy trong lúc build image)
RUN mvn -B -q package -DskipTests

# ---- Giai đoạn 2: image chạy, chỉ có JRE + jar ----
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

# Không chạy app bằng root
RUN addgroup -S app && adduser -S app -G app
USER app

COPY --from=build /app/target/*.jar app.jar

ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

EXPOSE 8080
# Dùng exec để JVM chạy ở PID 1 và nhận trực tiếp SIGTERM khi Docker dừng container (graceful shutdown)
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS:--XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom} -jar /app/app.jar"]

FROM runtime AS export-worker
USER root
RUN apk add --no-cache fontconfig font-dejavu
USER app

FROM runtime AS api
