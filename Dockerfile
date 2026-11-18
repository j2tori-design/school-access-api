# syntax=docker/dockerfile:1

# ---- 1단계: 빌드 (JDK) ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
# 의존성 정의만 먼저 복사해 두면 소스만 바뀐 경우 의존성 다운로드 레이어를 재사용한다
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew dependencies --no-daemon -q > /dev/null
COPY src src
# 테스트는 CI의 test 잡에서 실행하므로 이미지 빌드에서는 건너뛴다
RUN ./gradlew bootJar --no-daemon -x test \
 && java -Djarmode=tools -jar build/libs/app.jar extract --layers --launcher --destination extracted

# ---- 2단계: 실행 (JRE만, 비루트 사용자) ----
FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
# 자주 바뀌지 않는 레이어(라이브러리)부터 복사 → 배포 때 바뀐 애플리케이션 레이어만 전송
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
USER app
EXPOSE 8080
# 컨테이너 메모리 한도에 맞춰 힙 크기를 잡는다
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
