package io.github.j2tori.schoolaccess.contract

import graphql.ExecutionInput
import graphql.ParseAndValidate
import io.github.j2tori.schoolaccess.IntegrationTestSupport
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.graphql.execution.GraphQlSource
import org.springframework.graphql.test.tester.HttpGraphQlTester
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * 계약 테스트: README "쿼리 예시"는 클라이언트에게 공개한 사용법이므로 서버가 바뀌어도 그대로 동작해야 한다.
 *
 * README의 ```graphql 블록에서 연산을 하나씩 꺼내
 *  1) 모든 연산(쿼리·뮤테이션)은 현재 스키마로 파싱·검증되는지 확인하고
 *  2) 조회 쿼리는 실제로 실행해 오류 없이 data가 오는지 확인한다.
 * 뮤테이션은 공유 DB에 제보를 남겨 다른 테스트 결과를 바꿀 수 있어 실행하지 않고 검증만 한다
 * (실행 동작은 SurveyIdempotencyTest·SchoolGraphQlIntegrationTest가 맡는다).
 */
class DocumentedQueryContractTest : IntegrationTestSupport() {

    @Autowired
    lateinit var graphQlSource: GraphQlSource

    @Autowired
    lateinit var graphQl: HttpGraphQlTester

    @TestFactory
    fun `README 쿼리 예시가 현재 스키마에서 그대로 동작한다`(): List<DynamicTest> {
        val operations = documentedOperations()
        assertTrue(operations.size >= 5, "README에서 찾은 연산이 너무 적음: ${operations.size}")

        return operations.map { op ->
            DynamicTest.dynamicTest("${op.kind} · ${op.firstField}") {
                val result = ParseAndValidate.parseAndValidate(
                    graphQlSource.schema(), ExecutionInput.newExecutionInput(op.text).build(),
                )
                assertTrue(result.errors.isEmpty(), "스키마 검증 실패: ${result.errors}\n${op.text}")

                if (op.kind == "query") {
                    graphQl.document(op.text).execute().errors().verify()
                }
            }
        }
    }

    data class Operation(val kind: String, val firstField: String, val text: String)

    private fun documentedOperations(): List<Operation> {
        val readme = Files.readString(Path.of(System.getProperty("projectDir", ".")).resolve("README.md"))
        val blocks = Regex("```graphql\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
            .findAll(readme.replace("\r\n", "\n")).map { it.groupValues[1] }

        // 블록 하나에 연산이 여러 개 있다: 줄 맨 앞의 '{' 또는 'mutation'/'query'에서 새 연산이 시작된다
        val ops = mutableListOf<String>()
        for (block in blocks) {
            val current = StringBuilder()
            for (line in block.lines()) {
                if (line.startsWith("#")) continue
                val starts = line.startsWith("{") || line.startsWith("mutation") || line.startsWith("query")
                if (starts && current.isNotBlank()) {
                    ops += current.toString(); current.clear()
                }
                current.appendLine(line)
            }
            if (current.isNotBlank()) ops += current.toString()
        }
        return ops.map { text ->
            val kind = if (text.trimStart().startsWith("mutation")) "mutation" else "query"
            val field = Regex("\\{\\s*(\\w+)").find(text)?.groupValues?.get(1) ?: "?"
            Operation(kind, field, text.trim())
        }
    }
}
