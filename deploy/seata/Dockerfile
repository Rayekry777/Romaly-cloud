ARG SEATA_BASE_IMAGE
ARG JAVA_RUNTIME_IMAGE
FROM ${SEATA_BASE_IMAGE} AS seata-distribution

FROM ${JAVA_RUNTIME_IMAGE}
WORKDIR /seata-server

COPY --from=seata-distribution /seata-server /seata-server
COPY --from=seata-distribution /seata-server-entrypoint.sh /seata-server-entrypoint.sh
COPY --from=seata-distribution /seata-setup.sh /seata-setup.sh

COPY --chown=10001:10001 application.yml /seata-server/resources/application.yml
COPY --chown=10001:10001 mysql-connector-j.jar /seata-server/libs/jdbc/mysql-connector-j.jar

RUN mkdir -p /seata-server/logs \
    && chown -R 10001:10001 /seata-server/logs

USER 10001:10001
ENV HOME=/tmp \
    LOG_HOME=/seata-server/logs \
    LOADER_PATH=/seata-server/libs \
    JVM_XMS=128m \
    JVM_XMX=448m \
    JVM_XSS=512k \
    JVM_MetaspaceSize=96m \
    JVM_MaxMetaspaceSize=192m \
    JVM_MaxDirectMemorySize=192m

ENTRYPOINT ["/bin/bash", "/seata-server-entrypoint.sh"]

