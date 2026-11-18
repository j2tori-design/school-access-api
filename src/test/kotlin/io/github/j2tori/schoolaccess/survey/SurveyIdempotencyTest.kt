package io.github.j2tori.schoolaccess.survey

import io.github.j2tori.schoolaccess.IntegrationTestSupport
import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.school.School
import io.github.j2tori.schoolaccess.school.SchoolFilter
import io.github.j2tori.schoolaccess.school.SchoolQueryService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.graphql.execution.ErrorType
import org.springframework.graphql.test.tester.HttpGraphQlTester
import reactor.core.publisher.Flux
import reactor.core.scheduler.Schedulers
import kotlin.test.assertEquals

/**
 * 중복 요청·동시 요청에서도 기록이 정확한지 확인한다.
 * - 같은 요청(같은 clientRequestId)이 동시에 여러 번 와도 한 건만 저장되고, 모두 같은 결과를 받는다
 * - 서로 다른 제보가 동시에 와도 학교의 제보 카운터가 빠짐없이 올라간다
 */
class SurveyIdempotencyTest : IntegrationTestSupport() {

    @Autowired lateinit var surveys: SurveyService
    @Autowired lateinit var schools: SchoolQueryService
    @Autowired lateinit var template: ReactiveMongoTemplate
    @Autowired lateinit var graphQl: HttpGraphQlTester

    /** 다른 테스트와 겹치지 않도록 테스트마다 다른 학교를 쓴다 (정렬 순서 기준 index번째 학교) */
    private fun school(index: Int): School =
        schools.search(SchoolFilter(year = 2025), index, 1).block()!!.items.single()

    private fun reload(code: String): School = schools.findByCode(code).block()!!

    private fun storedCount(clientRequestId: String): Long =
        template.count(Query(Criteria.where("clientRequestId").`is`(clientRequestId)), SurveyReport::class.java).block()!!

    private fun input(requestId: String, code: String, observed: Grade = Grade.ADEQUATE) =
        SurveyReportInput(requestId, code, FacilityItem.CORRIDOR, observed, note = null, reporter = "동시성 테스트")

    @Test
    fun `같은 요청이 동시에 10번 와도 한 건만 저장되고 모두 같은 결과를 받는다`() {
        val target = school(100)
        val request = input("same-request-0001", target.code)

        // 10개 요청을 서로 다른 스레드에서 동시에 구독 → insert가 실제로 경쟁한다
        val results = Flux.range(0, 10)
            .flatMap({ surveys.submit(request).subscribeOn(Schedulers.parallel()) }, 10)
            .collectList()
            .block()!!

        assertEquals(10, results.size)
        assertEquals(1, results.map { it.id }.toSet().size, "모든 응답이 같은 제보를 가리켜야 한다")
        assertEquals(1, storedCount("same-request-0001"))
        assertEquals(target.surveyReportCount + 1, reload(target.code).surveyReportCount, "카운터는 한 번만 올라야 한다")
    }

    @Test
    fun `서로 다른 제보 20개가 동시에 와도 카운터가 빠짐없이 올라간다`() {
        val target = school(101)
        val disclosed = target.latestDisclosure()!!.grade(FacilityItem.CORRIDOR)
        val differentGrade = Grade.entries.first { it != disclosed }

        // 짝수 번째는 공시와 같은 등급, 홀수 번째는 다른 등급 → 불일치 10건
        Flux.range(0, 20)
            .flatMap({ i ->
                val observed = if (i % 2 == 0) disclosed else differentGrade
                surveys.submit(input("many-requests-%04d".format(i), target.code, observed))
                    .subscribeOn(Schedulers.parallel())
            }, 20)
            .collectList()
            .block()

        val after = reload(target.code)
        assertEquals(target.surveyReportCount + 20, after.surveyReportCount)
        assertEquals(target.surveyMismatchCount + 10, after.surveyMismatchCount)
    }

    @Test
    fun `GraphQL - 재시도하면 같은 제보를 돌려주고, 같은 키에 다른 내용이면 BAD_REQUEST`() {
        val code = school(102).code
        fun submit(grade: String) = graphQl.document(
            """
            mutation { submitSurveyReport(input: {
                clientRequestId: "graphql-retry-0001", schoolCode: "$code",
                item: TOILET, observedGrade: $grade, reporter: "재시도" }) { id clientRequestId } }
            """,
        ).execute()

        val first = submit("ADEQUATE").path("submitSurveyReport.id").entity(String::class.java).get()
        val retried = submit("ADEQUATE").path("submitSurveyReport.id").entity(String::class.java).get()
        assertEquals(first, retried)

        submit("NONE").errors().satisfy { errors ->
            assertEquals(ErrorType.BAD_REQUEST, errors.single().errorType)
        }

        graphQl.document("""{ school(code: "$code") { surveyReportCount surveyReports { id } } }""")
            .execute()
            .path("school.surveyReportCount").entity(Int::class.java).isEqualTo(1)
            .path("school.surveyReports").entityList(Any::class.java).hasSize(1)
    }
}
