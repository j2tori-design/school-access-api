package io.github.j2tori.schoolaccess

import io.github.j2tori.schoolaccess.config.EmbeddedMongo
import org.springframework.boot.runApplication

/**
 * MongoDB 설치 없이 로컬에서 띄우는 진입점: `./gradlew bootTestRun`
 * 내장 MongoDB를 먼저 띄우고 그 주소로 애플리케이션을 실행한다. (테스트 소스라 운영 jar에는 없음)
 */
fun main(args: Array<String>) {
    EmbeddedMongo.startAndRegister()
    runApplication<SchoolAccessApiApplication>(*args)
}
