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
import java.util.Base64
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

/** 커서 기반 목록 (GraphQL Relay Connection 형태) */
data class SchoolConnection(val edges: List<SchoolEdge>, val pageInfo: PageInfo)
data class SchoolEdge(val cursor: String, val node: School)
data class PageInfo(val hasNextPage: Boolean, val endCursor: String?)

/**
 * 커서 = 마지막으로 본 학교코드(_id)를 Base64로 감싼 값. 클라이언트는 내용을 해석하지 않고 그대로 돌려보낸다.
 * 정렬 키(_id)가 유일하므로 "_id > 커서"만으로 다음 페이지를 정확히 이어 갈 수 있다.
 */
object SchoolCursor {
    private const val PREFIX = "school:"

    fun encode(code: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString((PREFIX + code).toByteArray())

    fun decode(cursor: String): String {
        val decoded = runCatching { String(Base64.getUrlDecoder().decode(cursor)) }.getOrNull()
        require(decoded != null && decoded.startsWith(PREFIX)) { "잘못된 커서입니다" }
        return decoded.removePrefix(PREFIX)
    }
}

@Service
class SchoolQueryService(private val template: ReactiveMongoTemplate) {

    fun findByCode(code: String): Mono<School> =
        template.findById(code, School::class.java)
            .switchIfEmpty(Mono.error(NotFoundException("학교를 찾을 수 없습니다: $code")))

    fun search(filter: SchoolFilter, page: Int, size: Int): Mono<SchoolPage> {
        require(page >= 0) { "page는 0 이상이어야 합니다" }
        require(size in 1..MAX_PAGE_SIZE) { "size는 1~$MAX_PAGE_SIZE 사이여야 합니다" }

        val criteria = combine(buildCriteria(filter))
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

    /**
     * 커서 기반 페이지네이션. offset(skip)은 뒤 페이지로 갈수록 앞의 문서를 모두 건너뛰어야 하고,
     * 페이지를 넘기는 사이 데이터가 추가·삭제되면 항목이 중복되거나 빠진다.
     * 커서 방식은 "_id > 마지막으로 본 값" 조건으로 인덱스에서 바로 이어 읽으므로 두 문제가 없다.
     * (대신 임의의 n번째 페이지로 바로 이동할 수는 없다)
     */
    fun searchAfter(filter: SchoolFilter, first: Int, after: String?): Mono<SchoolConnection> {
        require(first in 1..MAX_PAGE_SIZE) { "first는 1~$MAX_PAGE_SIZE 사이여야 합니다" }

        val parts = buildCriteria(filter).toMutableList()
        after?.let { parts += Criteria.where("_id").gt(SchoolCursor.decode(it)) }
        // 한 건 더 읽어서 다음 페이지가 있는지 판단한다 (전체 count 쿼리 불필요)
        val query = Query(combine(parts)).with(Sort.by("_id")).limit(first + 1)

        return template.find(query, School::class.java).collectList().map { found ->
            val page = found.take(first)
            val edges = page.map { SchoolEdge(SchoolCursor.encode(it.code), it) }
            SchoolConnection(edges, PageInfo(hasNextPage = found.size > first, endCursor = edges.lastOrNull()?.cursor))
        }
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

    private fun combine(parts: List<Criteria>): Criteria =
        if (parts.isEmpty()) Criteria() else Criteria().andOperator(parts)

    private fun buildCriteria(f: SchoolFilter): List<Criteria> {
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
        return parts
    }

    companion object {
        const val MAX_PAGE_SIZE = 100
        const val MAX_RADIUS_METERS = 20_000.0
    }
}

class NotFoundException(message: String) : RuntimeException(message)
