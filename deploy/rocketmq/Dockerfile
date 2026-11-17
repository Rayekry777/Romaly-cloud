ARG JAVA_RUNTIME_IMAGE
FROM ${JAVA_RUNTIME_IMAGE}
COPY distribution/ /opt/rocketmq/
RUN mkdir -p /home/rocketmq/store /home/rocketmq/logs && chown -R 3000:3000 /home/rocketmq /opt/rocketmq
COPY --chown=3000:3000 broker.conf /etc/roamly/broker.conf
COPY --chown=3000:3000 start.sh /etc/roamly/start.sh
USER 3000:3000
ENV ROCKETMQ_HOME=/opt/rocketmq HOME=/home/rocketmq TZ=Asia/Shanghai
WORKDIR /opt/rocketmq/bin
ENTRYPOINT ["bash", "/etc/roamly/start.sh"]
