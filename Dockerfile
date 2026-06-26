# ============================================================
# Java异常智能排障Agent - Dockerfile
# 多阶段构建：构建阶段使用完整JDK，运行阶段仅使用JRE以减小镜像体积
# ============================================================

# ===== 阶段1: Maven构建 =====
FROM eclipse-temurin:17-jdk AS builder

WORKDIR /build

# 先复制pom.xml利用Docker缓存层（依赖不变时跳过下载）
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 \
    mvn dependency:go-offline -B

# 复制源代码并打包
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    mvn clean package -DskipTests -B && \
    mv target/*.jar target/app.jar

# ===== 阶段2: 运行时镜像 =====
FROM eclipse-temurin:17-jre

LABEL maintainer="troubleshoot-agent"
LABEL description="Java异常智能排障Agent"

# 安全：创建非root用户运行应用
RUN groupadd -r appuser && useradd -r -g appuser -d /app -s /sbin/nologin appuser

WORKDIR /app

# 从构建阶段复制jar包
COPY --from=builder /build/target/app.jar app.jar

# 设置文件权限
RUN chown -R appuser:appuser /app

# 切换到非root用户
USER appuser

# JVM参数优化（容器环境适配）
ENV JAVA_OPTS="-XX:+UseContainerSupport \
    -XX:MaxRAMPercentage=75.0 \
    -XX:InitialRAMPercentage=50.0 \
    -XX:+UseG1GC \
    -XX:+HeapDumpOnOutOfMemoryError \
    -XX:HeapDumpPath=/app/logs/heapdump.hprof \
    -Djava.security.egd=file:/dev/./urandom"

# 暴露应用端口
EXPOSE 8080

# 健康检查：每30秒检测一次，超时5秒，连续失败3次标记为unhealthy
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl -f http://localhost:8080/api/actuator/health || \
        curl -f http://localhost:8080/api/v1/stats/global || \
        exit 1

# 启动应用
ENTRYPOINT ["sh", "-c", "java ${JAVA_OPTS} -jar app.jar"]
