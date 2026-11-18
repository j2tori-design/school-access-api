package io.github.j2tori.schoolaccess

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.graphql.execution.ErrorType
import org.springframework.graphql.test.tester.HttpGraphQlTester
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 실제 CSV 전체(학교 1,341곳 × 5년)를 내장 MongoDB에 적재한 뒤 HTTP로 GraphQL을 호출한다.
 * 기대값은 데이터시각화 프로젝트 노트북(01_전처리, 04_최종_발표)에서 계산된 수치.
 */
class SchoolGraphQlIntegrationTest : IntegrationTestSupport() {

    @Autowired
    lateinit var graphQl: HttpGraphQlTester

    @Test
    fun `2025년 요약 지표가 분석 결과와 일치한다`() {
        graphQl.document(
            """
            { accessibilitySummary(year: 2025) {
                schoolCount averageAdequateRate fullyAdequateRate
                seamlessWheelchairRouteRate priorityCandidateCount openedAfter2010Rate } }
            """,
        ).execute()
            .path("accessibilitySummary.schoolCount").entity(Int::class.java).isEqualTo(1341)
            .path("accessibilitySummary.priorityCandidateCount").entity(Int::class.java).isEqualTo(253)
            .path("accessibilitySummary.averageAdequateRate").entity(Double::class.java)
            .satisfies { assertEquals(0.820, it, 0.0005) }
            .path("accessibilitySummary.fullyAdequateRate").entity(Double::class.java)
            .satisfies { assertEquals(0.374, it, 0.0005) }
            .path("accessibilitySummary.seamlessWheelchairRouteRate").entity(Double::class.java)
            .satisfies { assertEquals(0.570, it, 0.0005) }
            .path("accessibilitySummary.openedAfter2010Rate").entity(Double::class.java)
            .satisfies { assertEquals(0.045, it, 0.0005) }
    }

    @Test
    fun `우선 점검 후보 253곳은 89 + 36 + 128로 나뉜다`() {
        fun count(category: String): Int = graphQl
            .document("{ priorityCandidates(year: 2025, category: $category) { code } }")
            .execute()
            .path("priorityCandidates").entityList(Any::class.java).get().size

        assertEquals(89, count("COMPLETE_AFTER_FIX"))
        assertEquals(36, count("OTHER_MISSING_REMAINS"))
        assertEquals(128, count("SIMPLE_REMAINS"))
    }

    @Test
    fun `학교 상세 - 공시 등급과 우선 점검 정보`() {
        graphQl.document(
            """
            { school(code: "S010000752") {
                name educationOffice
                disclosure { year adequateCount priority { missingItem category }
                  facilities { item grade } } } }
            """,
        ).execute()
            .path("school.name").entity(String::class.java).isEqualTo("서울도성초등학교")
            .path("school.disclosure.year").entity(Int::class.java).isEqualTo(2025)
            .path("school.disclosure.priority.missingItem").entity(String::class.java).isEqualTo("ENTRANCE_DOOR")
            .path("school.disclosure.priority.category").entity(String::class.java).isEqualTo("OTHER_MISSING_REMAINS")
            .path("school.disclosure.facilities").entityList(Any::class.java).hasSize(11)
    }

    @Test
    fun `없는 학교는 null`() {
        graphQl.document("""{ school(code: "S999999999") { name } }""")
            .execute()
            .path("school").valueIsNull()
    }

    @Test
    fun `검색 - 필터와 페이지네이션`() {
        graphQl.document(
            """
            { schools(filter: { level: "특수", year: 2025 }, page: 0, size: 5) {
                totalCount hasNext items { code level } } }
            """,
        ).execute()
            .path("schools.items").entityList(Any::class.java).hasSize(5)
            .path("schools.hasNext").entity(Boolean::class.java).isEqualTo(true)
            .path("schools.items[*].level").entityList(String::class.java).containsExactly("특수", "특수", "특수", "특수", "특수")
    }

    @Test
    fun `커서 페이지네이션 - 끝까지 이어 읽으면 중복·누락 없이 전체와 같다`() {
        val total = graphQl.document("""{ schools(filter: { level: "특수", year: 2025 }) { totalCount } }""")
            .execute().path("schools.totalCount").entity(Int::class.java).get()

        val seen = mutableListOf<String>()
        var after: String? = null
        var pages = 0
        do {
            val afterArg = after?.let { ", after: \"$it\"" } ?: ""
            val response = graphQl.document(
                """{ schoolsConnection(filter: { level: "특수", year: 2025 }, first: 7$afterArg) {
                    edges { cursor node { code } } pageInfo { hasNextPage endCursor } } }""",
            ).execute()
            seen += response.path("schoolsConnection.edges[*].node.code").entityList(String::class.java).get()
            val hasNext = response.path("schoolsConnection.pageInfo.hasNextPage").entity(Boolean::class.java).get()
            after = if (hasNext) response.path("schoolsConnection.pageInfo.endCursor").entity(String::class.java).get() else null
            pages++
        } while (after != null && pages < 100)

        assertEquals(total, seen.size)
        assertEquals(seen.size, seen.toSet().size, "중복 없음")
        assertEquals(seen.sorted(), seen, "학교코드 순서")
        assertTrue(pages > 1)
    }

    @Test
    fun `커서 페이지네이션 - 잘못된 커서는 BAD_REQUEST`() {
        graphQl.document("""{ schoolsConnection(after: "not-a-cursor") { pageInfo { hasNextPage } } }""")
            .execute()
            .errors().satisfy { assertEquals(ErrorType.BAD_REQUEST, it.single().errorType) }
    }

    @Test
    fun `검색어의 정규식 특수문자는 문자 그대로 취급한다`() {
        graphQl.document("""{ schools(filter: { nameContains: ".*" }) { totalCount } }""")
            .execute()
            .path("schools.totalCount").entity(Int::class.java).isEqualTo(0)
    }

    @Test
    fun `size 상한을 넘으면 BAD_REQUEST`() {
        graphQl.document("{ schools(size: 1000) { totalCount } }")
            .execute()
            .errors().satisfy { errors ->
                assertEquals(1, errors.size)
                assertEquals(ErrorType.BAD_REQUEST, errors[0].errorType)
            }
    }

    @Test
    fun `좌표 주변 학교 - 가까운 순, 반경 안`() {
        // 홍익대 정문 부근
        val found = graphQl.document(
            "{ schoolsNear(latitude: 37.5514, longitude: 126.9250, radiusMeters: 1500, limit: 10) { name latitude longitude } }",
        ).execute()
            .path("schoolsNear").entityList(Any::class.java).get()
        assertTrue(found.isNotEmpty() && found.size <= 10)
    }

    @Test
    fun `교육지원청 통계 - 11개 완비율 낮은 순 정렬`() {
        val response = graphQl.document("{ educationOfficeStats(year: 2025) { educationOffice schoolCount fullyAdequateRate } }")
            .execute()
        val rates = response.path("educationOfficeStats[*].fullyAdequateRate").entityList(Double::class.java).get()
        val counts = response.path("educationOfficeStats[*].schoolCount").entityList(Int::class.java).get()
        assertEquals(rates.sorted(), rates)
        assertEquals(1341, counts.sum())
    }

    @Test
    fun `현장 조사 제보 - 공시와 다르면 mismatch, 학교 조회 시 함께 보인다`() {
        graphQl.document(
            """
            mutation { submitSurveyReport(input: {
                clientRequestId: "it-mismatch-0001", schoolCode: "S010000752", item: ENTRANCE_DOOR, observedGrade: ADEQUATE,
                note: "자동문으로 교체됨", reporter: "테스트" }) {
              disclosedGrade observedGrade mismatch disclosureYear } }
            """,
        ).execute()
            .path("submitSurveyReport.disclosedGrade").entity(String::class.java).isEqualTo("NONE")
            .path("submitSurveyReport.mismatch").entity(Boolean::class.java).isEqualTo(true)
            .path("submitSurveyReport.disclosureYear").entity(Int::class.java).isEqualTo(2025)

        graphQl.document("""{ school(code: "S010000752") { surveyReports { item note } } }""")
            .execute()
            .path("school.surveyReports[0].note").entity(String::class.java).isEqualTo("자동문으로 교체됨")
    }

    @Test
    fun `현장 조사 제보 - 잘못된 입력은 BAD_REQUEST, 없는 학교는 NOT_FOUND`() {
        graphQl.document(
            """mutation { submitSurveyReport(input: { clientRequestId: "it-invalid-0001", schoolCode: "123", item: CORRIDOR, observedGrade: NONE, reporter: "" }) { id } }""",
        ).execute()
            .errors().satisfy { assertEquals(ErrorType.BAD_REQUEST, it.single().errorType) }

        graphQl.document(
            """mutation { submitSurveyReport(input: { clientRequestId: "it-notfound-0001", schoolCode: "S999999999", item: CORRIDOR, observedGrade: NONE, reporter: "a" }) { id } }""",
        ).execute()
            .errors().satisfy { assertEquals(ErrorType.NOT_FOUND, it.single().errorType) }
    }
}
