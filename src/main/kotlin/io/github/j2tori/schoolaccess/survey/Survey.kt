package io.github.j2tori.schoolaccess.survey

import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.school.SchoolQueryService
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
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
}

interface SurveyReportRepository : ReactiveMongoRepository<SurveyReport, String> {
    fun findBySchoolCodeIn(codes: Collection<String>): Flux<SurveyReport>
}

data class SurveyReportInput(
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
)

@Service
class SurveyService(
    private val repository: SurveyReportRepository,
    private val schools: SchoolQueryService,
    private val clock: Clock,
) {
    fun submit(input: SurveyReportInput): Mono<SurveyReport> =
        schools.findByCode(input.schoolCode).flatMap { school ->
            val latest = school.latestDisclosure()
                ?: return@flatMap Mono.error(IllegalStateException("공시 자료가 없는 학교입니다: ${school.code}"))
            repository.save(
                SurveyReport(
                    schoolCode = school.code,
                    item = input.item,
                    observedGrade = input.observedGrade,
                    disclosedGrade = latest.grade(input.item),
                    disclosureYear = latest.year,
                    note = input.note?.trim()?.ifEmpty { null },
                    reporter = input.reporter.trim(),
                    createdAt = Instant.now(clock),
                ),
            )
        }

    /** 학교 여러 곳의 제보를 쿼리 한 번으로 가져온다 (GraphQL N+1 방지용) */
    fun findBySchoolCodes(codes: Collection<String>): Mono<Map<String, List<SurveyReport>>> =
        repository.findBySchoolCodeIn(codes).collectList().map { list -> list.groupBy { it.schoolCode } }
}
