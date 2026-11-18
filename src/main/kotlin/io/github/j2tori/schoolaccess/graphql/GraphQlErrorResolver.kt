package io.github.j2tori.schoolaccess.graphql

import io.github.j2tori.schoolaccess.school.NotFoundException
import io.github.j2tori.schoolaccess.survey.IdempotencyConflictException
import graphql.GraphQLError
import graphql.schema.DataFetchingEnvironment
import jakarta.validation.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.graphql.execution.DataFetcherExceptionResolverAdapter
import org.springframework.graphql.execution.ErrorType
import org.springframework.stereotype.Component

/**
 * 예외 → GraphQL 에러 분류. 클라이언트가 extensions.classification으로 분기할 수 있게 하고,
 * 예상하지 못한 예외는 내부 메시지를 노출하지 않는다.
 */
@Component
class GraphQlErrorResolver : DataFetcherExceptionResolverAdapter() {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun resolveToSingleError(ex: Throwable, env: DataFetchingEnvironment): GraphQLError? {
        val (type, message) = when (ex) {
            is NotFoundException -> ErrorType.NOT_FOUND to ex.message
            is ConstraintViolationException ->
                ErrorType.BAD_REQUEST to ex.constraintViolations.joinToString("; ") { "${it.propertyPath}: ${it.message}" }
            is IdempotencyConflictException -> ErrorType.BAD_REQUEST to ex.message
            is IllegalArgumentException -> ErrorType.BAD_REQUEST to ex.message
            is IllegalStateException -> ErrorType.BAD_REQUEST to ex.message
            else -> {
                log.error("처리되지 않은 오류: {}", env.executionStepInfo.path, ex)
                ErrorType.INTERNAL_ERROR to "서버 오류가 발생했습니다"
            }
        }
        return GraphQLError.newError()
            .errorType(type)
            .message(message ?: type.name)
            .path(env.executionStepInfo.path)
            .location(env.field.sourceLocation)
            .build()
    }
}
