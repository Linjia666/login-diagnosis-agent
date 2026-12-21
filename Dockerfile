# 主工程镜像：多阶段构建，同时把 MCP Server 的可执行 jar 一并打进运行镜像
# - 阶段 1：主工程（根 pom）Maven 打包
# - 阶段 2：MCP Server（mcp-server/pom.xml）Maven 打包（shade 生成 fat jar）
# - 阶段 3：JRE 运行时，只带两个 jar；MCP 路径通过环境变量 MCP_SERVER_JAR 覆盖 McpConfig 默认绝对路径

FROM maven:3.9-eclipse-temurin-17 AS app-build
WORKDIR /build
# 先只拷 pom 拉依赖：利用 Docker 层缓存，改代码时不用重新下载全部依赖
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
# 再拷源码编译打包（单测已在本地验过，镜像构建时跳过）
COPY src ./src
RUN mvn -B -ntp package -DskipTests

FROM maven:3.9-eclipse-temurin-17 AS mcp-build
WORKDIR /build
COPY mcp-server/pom.xml ./pom.xml
RUN mvn -B -ntp dependency:go-offline
COPY mcp-server/src ./src
RUN mvn -B -ntp package -DskipTests

FROM eclipse-temurin:17-jre
WORKDIR /app
ENV TZ=Asia/Shanghai \
    MCP_SERVER_JAR=/app/mcp/login-mcp-server-1.0.0.jar
COPY --from=app-build /build/target/login-diagnosis-agent-0.0.1-SNAPSHOT.jar /app/app.jar
COPY --from=mcp-build /build/target/login-mcp-server-1.0.0.jar /app/mcp/login-mcp-server-1.0.0.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
