FROM nexus3.onap.org:10001/eclipse-temurin:17-jre-alpine

WORKDIR /app
ADD usecase-ui-server-*-linux64.tar.gz ./
RUN install -d -o 65534 -g 65534 logs upload cache

USER 65534:65534
EXPOSE 8082
CMD ["/app/bin/run.sh"]
