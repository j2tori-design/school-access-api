package io.github.j2tori.schoolaccess.survey

import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.school.School
import io.github.j2tori.schoolaccess.school.SchoolQueryService
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.data.mongodb.repository.ReactiveMongoRepository
import org.springframework.stereotype.Service
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Clock
import java.time.Instant

/**
 * 현장 조사 기록. 프로젝트에서 팀원이 직접 걸어 보고 '공시 등급과 실제가 다른' 사례를 찾았던 과정을
 * 누구나 제보할 수 있는 기능으로 옮겼다. 공시(학교 입력)와 현장 관찰을 나란히 비교하는 것이 목적.
 */
@Document("survey_reports")
data class SurveyReport(
    @Id val id: String? = null,
    /** 클라이언트가 요청마다 만드는 멱등성 키. 재시도·더블클릭으로 같은 요청이 다시 와도 한 건만 저장된다 */
    @Indexed(unique = true) val clientRequestId: String,
    @Indexed val schoolCode: String,
    val item: FacilityItem,
    val observedGrade: Grade,
    /** 제보 시점 최신 공시의 등급 (비교 기준) */
    val disclosedGrade: Grade,
    val disclosureYear: Int,
    val note: String?,
    val reporter: String,
    val createdAt: Instant? = null,
) {
    /** 공시 등급과 현장 관찰이 다른가 */
    val mismatch: Boolean get() = observedGrade != disclosedGrade

    /** 같은 멱등성 키로 온 요청이 처음 요청과 같은 내용인가 */
    fun sameRequestAs(input: SurveyReportInput): Boolean =
        schoolCode == input.schoolCode &&
            item == input.item &&
            observedGrade == input.observedGrade &&
            note == input.normalizedNote() &&
            reporter == input.reporter.trim()
}

interface SurveyReportRepository : ReactiveMongoRepository<SurveyReport, String> {
    fun findBySchoolCodeIn(codes: Collection<String>): Flux<SurveyReport>
    fun findByClientRequestId(clientRequestId: String): Mono<SurveyReport>
}

data class SurveyReportInput(
    @field:NotBlank
    @field:Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "요청 ID는 영문·숫자·-·_ 8~64자입니다 (예: UUID)")
    val clientRequestId: String,
    @field:NotBlank
    @field:Pattern(regexp = "S\\d{9}", message = "학교코드는 S + 숫자 9자리입니다")
    val schoolCode: String,
    val item: FacilityItem,
    val observedGrade: Grade,
    @field:Size(max = 500, message = "메모는 500자 이하입니다")
    val note: String?,
    @field:NotBlank
    @field:Size(max = 30, message = "제보자 이름은 30자 이하입니다")
    val reporter: String,
) {
    fun normalizedNote(): String? = note?.trim()?.ifEmpty { null }
}

/** 같은 멱등성 키로 다른 내용의 요청이 온 경우 (클라이언트가 키를 재사용한 버그) */
class IdempotencyConflictException(message: String) : RuntimeException(message)

@Service
class SurveyService(
    private val repository: SurveyReportRepository,
    private val schools: SchoolQueryService,
    private val template: ReactiveMongoTemplate,
    private val clock: Clock,
) {
    /**
     * 제보 저장. 같은 clientRequestId가 다시 오면 새로 저장하지 않고 처음 저장된 결과를 그대로 돌려준다.
     *
     * "먼저 조회해서 없으면 저장"은 두 요청이 동시에 조회를 통과하면 둘 다 저장되는 경쟁 조건이 있다.
     * 그래서 조회 없이 바로 insert하고, 중복은 유니크 인덱스가 막게 한 뒤 DuplicateKeyException을 '이미 처리됨'으로 해석한다.
     */
    fun submit(input: SurveyReportInput): Mono<SurveyReport> =
        schools.findByCode(input.schoolCode).flatMap { school ->
            repository.insert(newReport(school, input))
                .flatMap { saved -> incrementCounters(saved).thenReturn(saved) }
                .onErrorResume(DuplicateKeyException::class.java) { replay(input) }
        }

    private fun newReport(school: School, input: SurveyReportInput): SurveyReport {
        val latest = school.latestDisclosure()
            ?: throw IllegalStateException("공시 자료가 없는 학교입니다: ${school.code}")
        return SurveyReport(
            clientRequestId = input.clientRequestId,
            schoolCode = school.code,
            item = input.item,
            observedGrade = input.observedGrade,
            disclosedGrade = latest.grade(input.item),
            disclosureYear = latest.year,
            note = input.normalizedNote(),
            reporter = input.reporter.trim(),
            createdAt = Instant.now(clock),
        )
    }

    /** 이미 처리된 요청: 처음 저장된 제보를 돌려준다. 카운터는 올리지 않는다 */
    private fun replay(input: SurveyReportInput): Mono<SurveyReport> =
        repository.findByClientRequestId(input.clientRequestId).flatMap { existing ->
            if (existing.sameRequestAs(input)) {
                Mono.just(existing)
            } else {
                Mono.error(IdempotencyConflictException("이미 다른 내용으로 처리된 요청 ID입니다: ${input.clientRequestId}"))
            }
        }

    /**
     * 학교 문서의 제보 카운터를 $inc로 올린다. 단일 문서 연산이라 동시에 여러 제보가 와도 숫자가 빠지지 않는다.
     * (제보 insert와 카운터 갱신은 서로 다른 문서라 원자적이지 않다. 카운터가 어긋나면 survey_reports에서 다시 셀 수 있다)
     */
    private fun incrementCounters(report: SurveyReport): Mono<Void> =
        template.updateFirst(
            Query(Criteria.where("_id").`is`(report.schoolCode)),
            Update().inc("surveyReportCount", 1).inc("surveyMismatchCount", if (report.mismatch) 1 else 0),
            School::class.java,
        ).then()

    /** 학교 여러 곳의 제보를 쿼리 한 번으로 가져온다 (GraphQL N+1 방지용) */
    fun findBySchoolCodes(codes: Collection<String>): Mono<Map<String, List<SurveyReport>>> =
        repository.findBySchoolCodeIn(codes).collectList().map { list -> list.groupBy { it.schoolCode } }
}
