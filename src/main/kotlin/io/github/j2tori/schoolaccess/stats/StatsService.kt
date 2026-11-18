package io.github.j2tori.schoolaccess.stats

import io.github.j2tori.schoolaccess.domain.FacilityItem
import org.bson.Document
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.aggregation.Aggregation.group
import org.springframework.data.mongodb.core.aggregation.Aggregation.match
import org.springframework.data.mongodb.core.aggregation.Aggregation.newAggregation
import org.springframework.data.mongodb.core.aggregation.Aggregation.sort
import org.springframework.data.mongodb.core.aggregation.Aggregation.unwind
import org.springframework.data.mongodb.core.aggregation.AggregationExpression
import org.springframework.data.mongodb.core.aggregation.ConditionalOperators
import org.springframework.data.mongodb.core.aggregation.GroupOperation
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.stereotype.Service
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

data class AccessibilitySummary(
    val year: Int,
    val schoolCount: Int,
    /** 11개 항목 평균 적정설치율 (분석 결과 2025년 82.0%) */
    val averageAdequateRate: Double,
    /** 11개 모두 적정인 학교 비율 (37.4%) */
    val fullyAdequateRate: Double,
    /** 주차장→화장실 휠체어 경로 7개 항목이 모두 적정인 비율 (57.0%) */
    val seamlessWheelchairRouteRate: Double,
    /** 목적지(주차·화장실)는 있는데 연결 항목에 미설치가 있는 학교 수 */
    val connectionGapCount: Int,
    /** 우선 현장 점검 후보 수 (253) */
    val priorityCandidateCount: Int,
    /** 2010년 이후 개교 학교 비율 (4.5%) */
    val openedAfter2010Rate: Double,
)

data class OfficeStat(
    val educationOffice: String,
    val schoolCount: Int,
    val fullyAdequateRate: Double,
    val seamlessWheelchairRouteRate: Double,
    val averageAdequateRate: Double,
    val priorityCandidateCount: Int,
)

/** 통계는 MongoDB 집계 파이프라인($unwind → $match → $group)으로 DB 안에서 계산한다. */
@Service
class StatsService(private val template: ReactiveMongoTemplate) {

    fun summary(year: Int): Mono<AccessibilitySummary> {
        val agg = newAggregation(
            unwind("disclosures"),
            match(Criteria.where("disclosures.year").`is`(year)),
            withMetrics(group())
                .sum(countIf(Criteria.where("disclosures.connectionGap").`is`(true))).`as`("gap")
                .sum(countIf(present("foundedYear"))).`as`("withYear")
                .sum(countIf(Criteria.where("foundedYear").gte(2010))).`as`("after2010"),
        )
        return template.aggregate(agg, COLLECTION, Document::class.java)
            .next()
            .map { d ->
                val total = d.int("total")
                AccessibilitySummary(
                    year = year,
                    schoolCount = total,
                    averageAdequateRate = d.double("avgAdequate") / FacilityItem.entries.size,
                    fullyAdequateRate = d.int("fully").toDouble() / total,
                    seamlessWheelchairRouteRate = d.int("wheelchair").toDouble() / total,
                    connectionGapCount = d.int("gap"),
                    priorityCandidateCount = d.int("priority"),
                    openedAfter2010Rate = d.int("after2010").toDouble() / d.int("withYear").coerceAtLeast(1),
                )
            }
    }

    fun byEducationOffice(year: Int): Flux<OfficeStat> {
        val agg = newAggregation(
            unwind("disclosures"),
            match(Criteria.where("disclosures.year").`is`(year)),
            withMetrics(group("educationOffice")),
            sort(Sort.by(Sort.Direction.ASC, "_id")),
        )
        return template.aggregate(agg, COLLECTION, Document::class.java)
            .map { d ->
                val total = d.int("total")
                OfficeStat(
                    educationOffice = d.getString("_id"),
                    schoolCount = total,
                    fullyAdequateRate = d.int("fully").toDouble() / total,
                    seamlessWheelchairRouteRate = d.int("wheelchair").toDouble() / total,
                    averageAdequateRate = d.double("avgAdequate") / FacilityItem.entries.size,
                    priorityCandidateCount = d.int("priority"),
                )
            }
            .sort(compareBy { it.fullyAdequateRate })
    }

    private fun withMetrics(group: GroupOperation): GroupOperation = group
        .count().`as`("total")
        .avg("disclosures.adequateCount").`as`("avgAdequate")
        .sum(countIf(Criteria.where("disclosures.fullyAdequate").`is`(true))).`as`("fully")
        .sum(countIf(Criteria.where("disclosures.seamlessWheelchairRoute").`is`(true))).`as`("wheelchair")
        .sum(countIf(present("disclosures.priority"))).`as`("priority")

    private fun countIf(c: Criteria) = ConditionalOperators.`when`(c).then(1).otherwise(0)
    private fun countIf(e: AggregationExpression) = ConditionalOperators.`when`(e).then(1).otherwise(0)

    /**
     * 필드가 있고 null이 아닌가. Spring Data는 null 필드를 저장하지 않는데, 집계 '식' 안에서는
     * 없는 필드가 null과 같지 않아서 {\$ne: [field, null]}이 항상 참이 된다.
     * BSON 정렬상 '없음' < null < 그 밖의 값이므로 {\$gt: [field, null]}로 판별한다.
     */
    private fun present(field: String) = AggregationExpression { Document("\$gt", listOf("\$$field", null)) }

    private fun Document.int(key: String): Int = (get(key) as Number).toInt()
    private fun Document.double(key: String): Double = (get(key) as Number).toDouble()

    companion object {
        private const val COLLECTION = "schools"
    }
}
