ARG JAVA_RUNTIME_IMAGE
FROM ${JAVA_RUNTIME_IMAGE}
WORKDIR /opt/nacos
COPY nacos-server.jar target/nacos-server.jar
COPY application.properties nacos-logback.xml roamly.properties conf/
COPY NacosHealthcheck.class .
RUN mkdir -p data logs && chown -R 10001:10001 /opt/nacos
USER 10001:10001
ENV TZ=Asia/Shanghai HOME=/opt/nacos
ENTRYPOINT ["java","-Xms128m","-Xmx384m","-XX:+ExitOnOutOfMemoryError","-Duser.timezone=Asia/Shanghai","-Duser.home=/opt/nacos","-Dnacos.standalone=true","-Dnacos.home=/opt/nacos","--add-opens=java.base/java.lang=ALL-UNNAMED","--add-opens=java.base/java.util=ALL-UNNAMED","-jar","target/nacos-server.jar","--spring.config.additional-location=file:/opt/nacos/conf/application.properties,file:/opt/nacos/conf/roamly.properties","--logging.config=file:/opt/nacos/conf/nacos-logback.xml"]
