package io.github.j2tori.schoolaccess

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
class SchoolAccessApiApplication {
    @Bean
    fun clock(): Clock = Clock.systemDefaultZone()
}

/** 운영 진입점. MongoDB 주소는 MONGODB_URI 환경변수로 받는다 (기본값 localhost:27017). */
fun main(args: Array<String>) {
    runApplication<SchoolAccessApiApplication>(*args)
}
