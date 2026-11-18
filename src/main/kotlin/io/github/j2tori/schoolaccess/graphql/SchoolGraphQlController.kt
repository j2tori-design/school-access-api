package io.github.j2tori.schoolaccess.graphql

import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.domain.PriorityCategory
import io.github.j2tori.schoolaccess.school.Disclosure
import io.github.j2tori.schoolaccess.school.NotFoundException
import io.github.j2tori.schoolaccess.school.School
import io.github.j2tori.schoolaccess.school.SchoolConnection
import io.github.j2tori.schoolaccess.school.SchoolFilter
import io.github.j2tori.schoolaccess.school.SchoolPage
import io.github.j2tori.schoolaccess.school.SchoolQueryService
import io.github.j2tori.schoolaccess.stats.AccessibilitySummary
import io.github.j2tori.schoolaccess.stats.OfficeStat
import io.github.j2tori.schoolaccess.stats.StatsService
import io.github.j2tori.schoolaccess.survey.SurveyReport
import io.github.j2tori.schoolaccess.survey.SurveyReportInput
import io.github.j2tori.schoolaccess.survey.SurveyService
import jakarta.validation.Valid
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.BatchMapping
import org.springframework.graphql.data.method.annotation.MutationMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.graphql.data.method.annotation.SchemaMapping
import org.springframework.stereotype.Controller
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

@Controller
class SchoolGraphQlController(
    private val schools: SchoolQueryService,
    private val stats: StatsService,
    private val surveys: SurveyService,
) {
    // ---------- Query ----------

    @QueryMapping
    fun school(@Argument code: String): Mono<School> =
        schools.findByCode(code).onErrorResume(NotFoundException::class.java) { Mono.empty() }

    @QueryMapping
    fun schools(@Argument filter: SchoolFilter?, @Argument page: Int, @Argument size: Int): Mono<SchoolPage> =
        schools.search(filter ?: SchoolFilter(), page, size)

    @QueryMapping
    fun schoolsConnection(@Argument filter: SchoolFilter?, @Argument first: Int, @Argument after: String?): Mono<SchoolConnection> =
        schools.searchAfter(filter ?: SchoolFilter(), first, after)

    @QueryMapping
    fun schoolsNear(
        @Argument latitude: Double,
        @Argument longitude: Double,
        @Argument radiusMeters: Double,
        @Argument limit: Int,
    ): Flux<School> = schools.near(latitude, longitude, radiusMeters, limit)

    @QueryMapping
    fun priorityCandidates(
        @Argument year: Int,
        @Argument educationOffice: String?,
        @Argument missingItem: FacilityItem?,
        @Argument category: PriorityCategory?,
    ): Flux<School> = schools.priorityCandidates(year, educationOffice, missingItem, category)

    @QueryMapping
    fun accessibilitySummary(@Argument year: Int): Mono<AccessibilitySummary> = stats.summary(year)

    @QueryMapping
    fun educationOfficeStats(@Argument year: Int): Flux<OfficeStat> = stats.byEducationOffice(year)

    // ---------- Mutation ----------

    @MutationMapping
    fun submitSurveyReport(@Argument @Valid input: SurveyReportInput): Mono<SurveyReport> = surveys.submit(input)

    // ---------- School 필드 ----------

    @SchemaMapping
    fun latitude(school: School): Double? = school.location?.y

    @SchemaMapping
    fun longitude(school: School): Double? = school.location?.x

    @SchemaMapping
    fun disclosure(school: School, @Argument year: Int?): Disclosure? =
        if (year == null) school.latestDisclosure() else school.disclosure(year)

    /** 학교 목록의 제보를 한 번에 조회 (학교 수만큼 쿼리가 나가는 N+1 문제 방지) */
    @BatchMapping
    fun surveyReports(schools: List<School>): Mono<Map<School, List<SurveyReport>>> =
        surveys.findBySchoolCodes(schools.map { it.code }).map { byCode ->
            schools.associateWith { byCode[it.code].orEmpty() }
        }

    // ---------- Disclosure 필드 ----------

    @SchemaMapping
    fun facilities(disclosure: Disclosure): List<FacilityStatusView> =
        FacilityItem.entries.map { FacilityStatusView(it, it.label, disclosure.grade(it)) }

    data class FacilityStatusView(val item: FacilityItem, val label: String, val grade: Grade)
}
