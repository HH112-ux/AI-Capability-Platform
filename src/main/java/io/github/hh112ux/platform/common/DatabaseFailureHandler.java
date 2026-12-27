package io.github.hh112ux.platform.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DatabaseFailureHandler {
    private static final Logger log = LoggerFactory.getLogger(DatabaseFailureHandler.class);

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ProblemDetail databaseFailure() {
        log.error("Database operation failed errorCategory=database errorCode=DATABASE_ERROR");
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "The database operation could not be completed.");
        problem.setTitle("DATABASE_ERROR");
        problem.setProperty("code", "DATABASE_ERROR");
        return problem;
    }
}
