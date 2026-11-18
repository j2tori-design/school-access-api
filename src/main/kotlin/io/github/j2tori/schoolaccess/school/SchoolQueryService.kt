package io.github.j2tori.schoolaccess.school

import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.PriorityCategory
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.geo.GeoJsonPoint
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.regex.Pattern

data class SchoolFilter(
    val nameContains: String? = null,
    val level: String? = null,
    val educationOffice: String? = null,
    val openedAfter2010: Boolean? = null,
    /** year와 함께 쓰면 그 해 공시에서 11개 모두 적정인지로 거른다 */
    val fullyAdequate: Boolean? = null,
    val year: Int? = null,
)

data class SchoolPage(val items: List<School>, val totalCount: Long, val page: Int, val size: Int) {
    val hasNext: Boolean get() = (page + 1).toLong() * size < totalCount
}

@Service
class SchoolQueryService(private val template: ReactiveMongoTemplate) {

    fun findByCode(code: String): Mono<School> =
        template.findById(code, School::class.java)
            .switchIfEmpty(Mono.error(NotFoundException("학교를 찾을 수 없습니다: $code")))

    fun search(filter: SchoolFilter, page: Int, size: Int): Mono<SchoolPage> {
        require(page >= 0) { "page는 0 이상이어야 합니다" }
        require(size in 1..MAX_PAGE_SIZE) { "size는 1~$MAX_PAGE_SIZE 사이여야 합니다" }

        val criteria = buildCriteria(filter)
        val countQuery = Query(criteria)
        val pageQuery = Query(criteria)
            .with(Sort.by("_id"))
            .skip(page.toLong() * size)
            .limit(size)

        return Mono.zip(
            template.find(pageQuery, School::class.java).collectList(),
            template.count(countQuery, School::class.java),
        ).map { t -> SchoolPage(t.t1, t.t2, page, size) }
    }

    /** 좌표 주변 학교 (2dsphere 인덱스 + \$nearSphere, 가까운 순) */
    fun near(latitude: Double, longitude: Double, radiusMeters: Double, limit: Int): Flux<School> {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "좌표 범위가 올바르지 않습니다" }
        require(radiusMeters > 0 && radiusMeters <= MAX_RADIUS_METERS) { "반경은 0 초과 ${MAX_RADIUS_METERS.toInt()}m 이하여야 합니다" }
        require(limit in 1..MAX_PAGE_SIZE) { "limit은 1~$MAX_PAGE_SIZE 사이여야 합니다" }

        val query = Query(
            Criteria.where("location").nearSphere(GeoJsonPoint(longitude, latitude)).maxDistance(radiusMeters),
        ).limit(limit)
        return template.find(query, School::class.java)
    }

    /** 연결 항목 미설치가 하나뿐인 '우선 현장 점검 후보' */
    fun priorityCandidates(
        year: Int,
        educationOffice: String?,
        missingItem: FacilityItem?,
        category: PriorityCategory?,
    ): Flux<School> {
        val inDisclosure = Criteria.where("year").`is`(year).and("priority").ne(null)
        missingItem?.let { inDisclosure.and("priority.missingItem").`is`(it.name) }
        category?.let { inDisclosure.and("priority.category").`is`(it.name) }

        val criteria = Criteria.where("disclosures").elemMatch(inDisclosure)
        educationOffice?.let { criteria.and("educationOffice").`is`(it) }
        return template.find(Query(criteria).with(Sort.by("educationOffice", "_id")), School::class.java)
    }

    private fun buildCriteria(f: SchoolFilter): Criteria {
        val parts = mutableListOf<Criteria>()
        // 사용자 입력은 정규식으로 해석되지 않도록 quote 처리 (ReDoS·의도치 않은 매칭 방지)
        f.nameContains?.takeIf { it.isNotBlank() }?.let {
            parts += Criteria.where("name").regex(Pattern.quote(it.trim()))
        }
        f.level?.let { parts += Criteria.where("level").`is`(it) }
        f.educationOffice?.let { parts += Criteria.where("educationOffice").`is`(it) }
        f.openedAfter2010?.let {
            parts += if (it) Criteria.where("foundedYear").gte(2010) else Criteria.where("foundedYear").lt(2010)
        }
        if (f.fullyAdequate != null) {
            requireNotNull(f.year) { "fullyAdequate 필터는 year와 함께 써야 합니다" }
            parts += Criteria.where("disclosures")
                .elemMatch(Criteria.where("year").`is`(f.year).and("fullyAdequate").`is`(f.fullyAdequate))
        } else if (f.year != null) {
            parts += Criteria.where("disclosures.year").`is`(f.year)
        }
        return if (parts.isEmpty()) Criteria() else Criteria().andOperator(parts)
    }

    companion object {
        const val MAX_PAGE_SIZE = 100
        const val MAX_RADIUS_METERS = 20_000.0
    }
}

class NotFoundException(message: String) : RuntimeException(message)
