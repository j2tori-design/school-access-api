package io.github.j2tori.schoolaccess.school

import io.github.j2tori.schoolaccess.domain.AccessibilityRules
import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.domain.PriorityInfo
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.geo.GeoJsonPoint
import org.springframework.data.mongodb.core.mapping.Document

/**
 * 학교 한 곳 = 문서 하나. 연도별 공시(최대 5건, 2021~2025)는 문서 안에 내장한다.
 * 공시 건수가 작고 상한이 있으며 항상 학교와 함께 읽히므로 별도 컬렉션 + 조인보다 내장이 유리하다.
 */
@Document("schools")
data class School(
    @Id val code: String,
    val name: String,
    val level: String,
    val foundation: String,
    val educationOffice: String,
    val district: String,
    val foundedYear: Int?,
    val location: GeoJsonPoint?,
    val disclosures: List<Disclosure>,
    /** 현장 제보 수. 제보가 저장될 때 $inc로 원자적으로 올린다 (읽고-더하고-쓰기 경쟁 조건 방지) */
    val surveyReportCount: Int = 0,
    /** 그중 공시 등급과 현장 관찰이 다른 제보 수 */
    val surveyMismatchCount: Int = 0,
) {
    val openedAfter2010: Boolean? get() = foundedYear?.let { it >= 2010 }

    fun disclosure(year: Int): Disclosure? = disclosures.firstOrNull { it.year == year }
    fun latestDisclosure(): Disclosure? = disclosures.maxByOrNull { it.year }
}

/** 한 해의 공시. 파생 지표는 저장 시점에 도메인 규칙으로 계산해 두어 조회·집계가 단순해진다. */
data class Disclosure(
    val year: Int,
    /** 키 = FacilityItem.name, 값 = 등급 점수(0/1/2) */
    val facilities: Map<String, Int>,
    val adequateCount: Int,
    val fullyAdequate: Boolean,
    val destinationInstalled: Boolean,
    val linkMissingCount: Int,
    val connectionGap: Boolean,
    val seamlessWheelchairRoute: Boolean,
    val priority: PriorityInfo?,
) {
    fun grade(item: FacilityItem): Grade = Grade.of(facilities.getValue(item.name))

    companion object {
        fun of(year: Int, grades: Map<FacilityItem, Grade>): Disclosure {
            val e = AccessibilityRules.evaluate(grades)
            return Disclosure(
                year = year,
                facilities = grades.entries.associate { (k, v) -> k.name to v.score },
                adequateCount = e.adequateCount,
                fullyAdequate = e.fullyAdequate,
                destinationInstalled = e.destinationInstalled,
                linkMissingCount = e.linkMissingCount,
                connectionGap = e.connectionGap,
                seamlessWheelchairRoute = e.seamlessWheelchairRoute,
                priority = e.priority,
            )
        }
    }
}
