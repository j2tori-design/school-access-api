package io.github.j2tori.schoolaccess.importer

import io.github.j2tori.schoolaccess.domain.FacilityItem
import io.github.j2tori.schoolaccess.domain.Grade
import io.github.j2tori.schoolaccess.school.Disclosure
import io.github.j2tori.schoolaccess.school.School
import io.github.j2tori.schoolaccess.survey.SurveyReport
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.core.io.Resource
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.geo.GeoJsonPoint
import org.springframework.data.mongodb.core.index.GeoSpatialIndexType
import org.springframework.data.mongodb.core.index.GeospatialIndex
import org.springframework.data.mongodb.core.index.Index
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

/**
 * 데이터시각화 프로젝트의 전처리 결과(학교편의시설_패널_2021_2025.csv)를 MongoDB에 적재한다.
 * - 분석과 같은 범위: 초·중·고·특수학교(초중고특 = True)
 * - 파생 지표(적정개수, 연결 공백, 우선 점검 후보 등)는 CSV 값을 쓰지 않고 도메인 규칙으로 다시 계산한다.
 *   → 테스트에서 분석 노트북 수치(82.0%, 37.4%, 57%, 253곳)와 일치하는지 검증한다.
 * - 컬렉션이 비어 있을 때만 적재 (재시작해도 중복 적재 없음)
 */
@Component
class SchoolDataImporter(
    private val template: ReactiveMongoTemplate,
    @Value("\${app.import.panel-csv}") private val panelCsv: Resource,
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        importIfEmpty().block()
    }

    fun importIfEmpty(): Mono<Long> =
        ensureIndexes()
            .then(template.count(org.springframework.data.mongodb.core.query.Query(), School::class.java))
            .flatMap { existing ->
                if (existing > 0) {
                    log.info("schools 컬렉션에 이미 {}건이 있어 적재를 건너뜁니다", existing)
                    Mono.just(0L)
                } else {
                    val schools = parse()
                    template.insertAll(schools).count()
                        .doOnNext { log.info("학교 {}곳 적재 완료", it) }
                        // 여러 Pod가 동시에 빈 DB를 보고 적재를 시작한 경우: _id(학교코드) 충돌로 늦은 쪽이 실패한다.
                        // 먼저 시작한 인스턴스가 적재 중이므로 늦은 쪽은 건너뛰고 정상 기동한다.
                        .onErrorResume(DuplicateKeyException::class.java) {
                            log.warn("다른 인스턴스가 이미 적재 중이어서 건너뜁니다")
                            Mono.just(0L)
                        }
                }
            }

    private fun ensureIndexes(): Mono<Void> {
        val ops = template.indexOps(School::class.java)
        return Mono.`when`(
            ops.createIndex(GeospatialIndex("location").typed(GeoSpatialIndexType.GEO_2DSPHERE)),
            ops.createIndex(Index().on("educationOffice", Sort.Direction.ASC)),
            ops.createIndex(Index().on("disclosures.year", Sort.Direction.ASC)),
            // 멱등성 키: 같은 요청이 동시에 여러 번 와도 DB가 한 건만 받아들이게 하는 최종 방어선.
            // 요청을 받기 전에 확실히 만들어 두려고 명시적으로 생성 (@Indexed 자동 생성과 이름을 맞춰 충돌 방지)
            template.indexOps(SurveyReport::class.java)
                .createIndex(Index().on("clientRequestId", Sort.Direction.ASC).unique().named("clientRequestId")),
            template.indexOps(SurveyReport::class.java).createIndex(Index().on("schoolCode", Sort.Direction.ASC).named("schoolCode")),
        )
    }

    fun parse(): List<School> {
        val lines = panelCsv.inputStream.bufferedReader(StandardCharsets.UTF_8).readLines()
        val header = Csv.parseLine(lines.first().removePrefix("﻿"))
        val col = header.withIndex().associate { (i, name) -> name to i }

        val rows = lines.drop(1).filter { it.isNotBlank() }.map { line ->
            val v = Csv.parseLine(line)
            check(v.size == header.size) { "열 개수 불일치(${v.size} != ${header.size}): $line" }
            Row(v, col)
        }

        return rows
            .filter { it["초중고특"] == "True" }
            .groupBy { it["학교코드"] }
            .map { (code, schoolRows) ->
                val sorted = schoolRows.sortedBy { it["공시연도"].toInt() }
                val latest = sorted.last()
                val lat = latest["위도"].toDoubleOrNull()
                val lng = latest["경도"].toDoubleOrNull()
                School(
                    code = code,
                    name = latest["학교명"],
                    level = latest["학교급"],
                    foundation = latest["설립구분"],
                    educationOffice = latest["교육지원청"],
                    district = latest["자치구"],
                    foundedYear = latest["설립연도"].toDoubleOrNull()?.toInt(),
                    location = if (lat != null && lng != null) GeoJsonPoint(lng, lat) else null,
                    disclosures = sorted.map { r ->
                        Disclosure.of(
                            year = r["공시연도"].toInt(),
                            grades = FacilityItem.entries.associateWith { Grade.of(r[it.label].toInt()) },
                        )
                    },
                )
            }
    }

    private class Row(private val values: List<String>, private val col: Map<String, Int>) {
        operator fun get(name: String): String =
            values[col[name] ?: throw IllegalArgumentException("CSV에 '$name' 열이 없습니다")]
    }
}

/** 따옴표("...")와 이스케이프("")를 처리하는 최소 CSV 파서 */
object Csv {
    fun parseLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}
