package com.example.schoolaccess

import com.example.schoolaccess.config.EmbeddedMongo
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
class SchoolAccessApiApplication {
    @Bean
    fun clock(): Clock = Clock.systemDefaultZone()
}

fun main(args: Array<String>) {
    // MONGODB_URI가 없으면 내장 MongoDB를 띄워 설치 없이 바로 실행할 수 있게 한다
    if (System.getenv("MONGODB_URI").isNullOrBlank()) {
        EmbeddedMongo.startAndRegister()
    }
    runApplication<SchoolAccessApiApplication>(*args)
}
