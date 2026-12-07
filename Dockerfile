FROM eclipse-temurin:17-jre

WORKDIR /opt/astra
ARG ASTRA_JAR=astra-server/target/astra-server-0.1.0-SNAPSHOT.jar
COPY --chown=10001:10001 --chmod=0444 ${ASTRA_JAR} astra-server.jar

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/astra/astra-server.jar"]
