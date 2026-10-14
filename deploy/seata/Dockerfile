ARG SEATA_BASE_IMAGE
FROM ${SEATA_BASE_IMAGE}

RUN groupadd --gid 10001 roamly \
    && useradd --uid 10001 --gid 10001 --home-dir /home/roamly --create-home --shell /usr/sbin/nologin roamly \
    && mkdir -p /seata-server/logs \
    && chown -R 10001:10001 /home/roamly /seata-server/logs

COPY --chown=10001:10001 application.yml /seata-server/resources/application.yml

USER 10001:10001
ENV HOME=/home/roamly \
    LOG_HOME=/seata-server/logs \
    JVM_XMS=128m \
    JVM_XMX=448m \
    JVM_XSS=512k \
    JVM_MetaspaceSize=96m \
    JVM_MaxMetaspaceSize=192m \
    JVM_MaxDirectMemorySize=192m

