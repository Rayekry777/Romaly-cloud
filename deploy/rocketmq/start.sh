#!/usr/bin/env bash
set -euo pipefail
export JAVA_TOOL_OPTIONS="--add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED -XX:+ExitOnOutOfMemoryError"
case "${1:-}" in
  nameserver)
    exec java -Xms64m -Xmx128m -XX:MaxDirectMemorySize=64m -XX:ActiveProcessorCount=2 \
      -Duser.home=/home/rocketmq -Dfile.encoding=UTF-8 \
      -cp "${ROCKETMQ_HOME}/conf:${ROCKETMQ_HOME}/lib/*" org.apache.rocketmq.namesrv.NamesrvStartup
    ;;
  broker)
    umask 077
    cat /etc/roamly/broker.conf /run/roamly/broker-auth.properties > /tmp/roamly-broker.conf
    exec java -Xms256m -Xmx512m -XX:MaxDirectMemorySize=128m -XX:ActiveProcessorCount=2 \
      -Duser.home=/home/rocketmq -Dfile.encoding=UTF-8 -Djava.io.tmpdir=/home/rocketmq/native \
      -cp "${ROCKETMQ_HOME}/conf:${ROCKETMQ_HOME}/lib/*" org.apache.rocketmq.broker.BrokerStartup \
      -n rocketmq-nameserver:9876 -c /tmp/roamly-broker.conf
    ;;
  *) echo 'Expected nameserver or broker' >&2; exit 2 ;;
esac
