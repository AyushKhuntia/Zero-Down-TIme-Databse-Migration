package com.zdt.green.web;

import com.zdt.green.migration.MigrationStateException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> onValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest().body(body("VALIDATION_FAILED", detail, null));
    }

    /**
     * A migration step is out of order. 409 with the missing step named, because
     * "500 internal server error" during a cutover is the least useful sentence in
     * software.
     */
    @ExceptionHandler(MigrationStateException.class)
    public ResponseEntity<Map<String, Object>> onMigrationState(MigrationStateException ex) {
        log.warn("Refused a request because of the current migration state: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(body("MIGRATION_STATE", ex.getMessage(), ex.getRemedy()));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> onDatabase(DataAccessException ex) {
        log.error("Database call failed in GREEN v2", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("DATABASE_ERROR", rootMessage(ex),
                        "Check whether a migration ran that this deployment has not noticed yet: "
                                + "POST /api/admin/schema/refresh"));
    }

    private static Map<String, Object> body(String code, String detail, String remedy) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("timestamp", Instant.now().toString());
        map.put("servedBy", "GREEN v2");
        map.put("code", code);
        map.put("detail", detail);
        if (remedy != null) {
            map.put("remedy", remedy);
        }
        return map;
    }

    private static String rootMessage(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        return cursor.getMessage();
    }
}
