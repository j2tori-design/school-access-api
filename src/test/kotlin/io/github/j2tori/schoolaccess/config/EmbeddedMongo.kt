package io.github.j2tori.schoolaccess.config

import de.flapdoodle.embed.mongo.distribution.Version
import de.flapdoodle.embed.mongo.transitions.Mongod
import de.flapdoodle.embed.mongo.transitions.RunningMongodProcess
import de.flapdoodle.reverse.TransitionWalker

/**
 * 로컬 실행·테스트 전용 내장 MongoDB. 프로세스당 한 번만 띄운다.
 * 테스트 소스에만 두어 운영 jar(bootJar)에는 포함되지 않는다.
 */
object EmbeddedMongo {
    private var running: TransitionWalker.ReachedState<RunningMongodProcess>? = null

    @Synchronized
    fun uri(): String {
        val state = running ?: Mongod.instance().start(Version.Main.V7_0).also { s ->
            running = s
            Runtime.getRuntime().addShutdownHook(Thread { s.close() })
        }
        val address = state.current().serverAddress
        return "mongodb://${address.host}:${address.port}/school_access"
    }

    fun startAndRegister() {
        val uri = uri()
        // Spring Boot 4(spring.mongodb.*)와 이전 키(spring.data.mongodb.*) 모두 지정
        System.setProperty("spring.mongodb.uri", uri)
        System.setProperty("spring.data.mongodb.uri", uri)
    }
}
