ARG XXL_JOB_BASE_IMAGE=xuxueli/xxl-job-admin@sha256:fa6ad9343f41be414446685f00c28456444577c8209948760c8089b493c39e35
ARG JAVA_RUNTIME_IMAGE=mcr.microsoft.com/openjdk/jdk@sha256:803c332e11faff2e697b5edd901488628c8ee6347f737d956ddfa1f7e17e7157
FROM ${XXL_JOB_BASE_IMAGE} AS upstream

FROM ${JAVA_RUNTIME_IMAGE}
WORKDIR /app
ENV TZ=Asia/Shanghai LOG_HOME=/tmp/xxl-job-admin
COPY --from=upstream /app.jar /app/application.jar
COPY --chown=10001:10001 XxlJobHealthcheck.class /app/XxlJobHealthcheck.class
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar /app/application.jar"]
