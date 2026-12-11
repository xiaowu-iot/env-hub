# 运行镜像：用已经构建好的 jar，不在镜像里编译。在仓库根目录执行：
#   (cd env-hub-web && npm ci && npm run build)
#   mvn -B verify -Pweb
#   docker build -f docker/Dockerfile -t env-hub .

FROM eclipse-temurin:21-jre

RUN groupadd --system eh && useradd --system --gid eh --home /app eh \
    && apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY env-hub-server/target/env-hub.jar ./env-hub.jar
RUN mkdir -p /app/data /app/config /app/logs && chown -R eh:eh /app
USER eh

# data：H2 数据库、密钥文件（data/keys，和数据库分开备份）、导出文件；logs：运行日志
VOLUME ["/app/data", "/app/logs"]

# Web / HJ 212 接入
EXPOSE 8087 9212

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseZGC"

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8087/actuator/health || exit 1

# 部署配置放在挂载的 /app/config/application.yml（参考 config/application.yml.example），没有也能启动
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/env-hub.jar --spring.config.additional-location=optional:file:/app/config/"]
