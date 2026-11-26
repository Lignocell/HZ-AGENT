# 阶段 1：构建 Vue 前端静态页面
FROM node:22-alpine AS frontend-builder
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# 阶段 2：编译 Spring Boot 后端并打包前端静态资源
FROM maven:3.9-eclipse-temurin-17 AS backend-builder
WORKDIR /app
COPY pom.xml ./
RUN mvn -B dependency:go-offline
COPY src ./src
COPY --from=frontend-builder /web/dist ./src/main/resources/static
RUN mvn -B package -DskipTests

# 阶段 3：最小化运行镜像（仅包含 JRE 与成品 JAR）
FROM eclipse-temurin:17-jre
WORKDIR /app
ENV TZ=Asia/Shanghai
COPY --from=backend-builder /app/target/hz_agent-*.jar ./app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
