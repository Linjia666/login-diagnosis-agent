# 多阶段构建：第一阶段在容器里编译，免得依赖本机先打 jar
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
# 先只拷 pom 拉依赖：利用 Docker 层缓存，改代码时不用重新下载全部依赖
COPY pom.xml .
RUN mvn dependency:go-offline -B
# 再拷源码编译打包（单测已在本地验过，镜像构建时跳过）
COPY src ./src
RUN mvn package -DskipTests -B

# 第二阶段：只带 JRE 运行，镜像更小
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/target/*.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]