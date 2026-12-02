package io.github.j2tori.schoolaccess.contract

import graphql.schema.idl.SchemaPrinter
import io.github.j2tori.schoolaccess.IntegrationTestSupport
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.graphql.execution.GraphQlSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.fail

/**
 * 스키마 변경 감지: 애플리케이션이 실제로 노출하는 GraphQL 스키마를 출력해 커밋된 스냅샷과 비교한다.
 *
 * 스키마는 클라이언트와의 약속이라, 필드 삭제·타입 변경·nullable 변경이 리뷰 없이 들어가면 화면이 깨진다.
 * 내장 지시어(@defer 등) 정의는 graphql-java 버전마다 달라져 비교에서 뺀다.
 * 의도한 변경이면 `./gradlew test -PupdateSnapshots`로 스냅샷을 갱신하고 그 diff를 커밋에 함께 올린다.
 * 실패하면 실제 스키마를 build/snapshots/schema.actual.graphqls에 남긴다 (CI 아티팩트로 업로드).
 */
class SchemaSnapshotTest : IntegrationTestSupport() {

    @Autowired
    lateinit var graphQlSource: GraphQlSource

    private val projectDir = Path.of(System.getProperty("projectDir", "."))
    private val snapshot = projectDir.resolve("src/test/resources/snapshots/schema.graphqls")

    @Test
    fun `노출 스키마가 커밋된 스냅샷과 같다`() {
        val actual = SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false)).print(graphQlSource.schema())
            .replace("\r\n", "\n")

        if (System.getProperty("updateSnapshots") == "true" || Files.notExists(snapshot)) {
            val created = Files.notExists(snapshot)
            Files.createDirectories(snapshot.parent)
            Files.writeString(snapshot, actual)
            if (created) fail("스냅샷이 없어 새로 만들었습니다: $snapshot — 내용을 확인하고 커밋한 뒤 다시 실행하세요")
            return
        }

        val expected = Files.readString(snapshot).replace("\r\n", "\n")
        if (actual != expected) {
            val out = projectDir.resolve("build/snapshots/schema.actual.graphqls")
            Files.createDirectories(out.parent)
            Files.writeString(out, actual)
            fail("GraphQL 스키마가 스냅샷과 다릅니다.\n${firstDifferences(expected, actual)}\n실제 스키마: $out\n" +
                "의도한 변경이면 ./gradlew test -PupdateSnapshots 로 갱신하세요.")
        }
    }

    /** 위치가 아니라 내용으로 비교한다 (한 줄이 빠져도 뒤의 모든 줄이 다르게 보이지 않게). */
    private fun firstDifferences(expected: String, actual: String, limit: Int = 20): String {
        val e = expected.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val a = actual.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val removed = (e - a.toSet()).take(limit).map { "  - $it" }
        val added = (a - e.toSet()).take(limit).map { "  + $it" }
        return (listOf("스냅샷에만 있음(삭제·변경됨):") + removed.ifEmpty { listOf("  (없음)") } +
            listOf("실제에만 있음(추가·변경됨):") + added.ifEmpty { listOf("  (없음)") }).joinToString("\n")
    }
}
