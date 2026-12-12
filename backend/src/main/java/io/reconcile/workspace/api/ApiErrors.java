package io.reconcile.workspace.api;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiErrors extends ResponseEntityExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ApiException.class)
    ProblemDetail domain(ApiException error) {
        return problem(error.status(), error.code(), error.getMessage());
    }

    @ExceptionHandler({ConstraintViolationException.class, BindException.class})
    ProblemDetail invalidRequest(Exception error) {
        return problem(
                HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Check the required fields and values.");
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail databaseFailure(DataAccessException error) {
        LOG.error("workspace_database_error type={}", error.getClass().getSimpleName());
        return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "DATABASE_ERROR",
                "The workspace data operation failed.");
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception error,
            Object body,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        if (error instanceof MaxUploadSizeExceededException) {
            body = problem(status, "UPLOAD_TOO_LARGE", "Each CSV must be at most 2 MiB.");
        } else if (error instanceof HandlerMethodValidationException
                || error instanceof MissingServletRequestPartException
                || error instanceof HttpMessageNotReadableException) {
            body = problem(status, "INVALID_REQUEST", "Check the required fields and values.");
        } else if (!(body instanceof ProblemDetail) && error instanceof ResponseStatusException) {
            body = problem(status, "REQUEST_FAILED", "The request could not be processed.");
        }
        if (body instanceof ProblemDetail detail
                && (detail.getProperties() == null
                        || !detail.getProperties().containsKey("code"))) {
            detail.setProperty("code", "REQUEST_FAILED");
        }
        return super.handleExceptionInternal(error, body, headers, status, request);
    }

    private ProblemDetail problem(HttpStatusCode status, String code, String message) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(status, message);
        detail.setProperty("code", code);
        return detail;
    }
}
