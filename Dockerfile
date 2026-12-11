# Beacon in a container.
#
#   docker build -t beacon .
#   docker run -it -v beacon-data:/data -p 19132:19132/udp -p 19132:19132/tcp -p 19136:19136/udp beacon
#
# /data holds config.yml, logs, plugins and the NetherNet identity: keep it in a volume. With -it the
# first start runs the setup wizard; without a terminal the commented default config.yml is written.
# Backend addresses are seen from inside the container: 127.0.0.1 is the container itself.

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
# Wrapper and build scripts first, so the Gradle download and dependencies stay cached across code changes.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon --version
COPY . .
ARG RELEASE=false
RUN chmod +x gradlew \
    && if [ "$RELEASE" = "true" ]; then FLAG=-Prelease; else FLAG=; fi \
    && ./gradlew --no-daemon $FLAG :beacon-proxy:shadowJar \
    && cp beacon-proxy/build/libs/Beacon.jar /Beacon.jar

FROM eclipse-temurin:25-jre
RUN groupadd --system beacon && useradd --system --gid beacon --home-dir /data beacon \
    && mkdir -p /data /opt/beacon && chown beacon:beacon /data
COPY --from=build /Beacon.jar /opt/beacon/Beacon.jar
COPY --chmod=755 scripts/docker-entrypoint.sh /usr/local/bin/beacon-entrypoint
WORKDIR /data
VOLUME /data
# Bedrock (RakNet), NetherNet signaling and WebRTC media, Beacon-PNX link.
EXPOSE 19132/udp 19132/tcp 19136/udp 19300/tcp
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+ExitOnOutOfMemoryError"
# Fixes the owner of /data, then runs Beacon as the beacon user. Java gets the stop signal itself, so
# "docker stop" shuts Beacon down cleanly (players moved, data saved).
ENTRYPOINT ["beacon-entrypoint"]
STOPSIGNAL SIGTERM
