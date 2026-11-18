package io.github.j2tori.schoolaccess

import io.github.j2tori.schoolaccess.config.EmbeddedMongo
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * 통합 테스트 공통 설정. 실제 CSV 전체를 내장 MongoDB에 적재한 애플리케이션을 띄운다.
 * 모든 통합 테스트가 이 클래스를 상속해 같은 Spring 컨텍스트(와 같은 DB)를 재사용한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureHttpGraphQlTester
abstract class IntegrationTestSupport {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun mongo(registry: DynamicPropertyRegistry) {
            val uri = EmbeddedMongo.uri()
            registry.add("spring.mongodb.uri") { uri }
            registry.add("spring.data.mongodb.uri") { uri }
        }
    }
}
