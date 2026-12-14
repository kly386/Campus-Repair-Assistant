package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.service.ErrorLogService;
import com.example.campusrepair.util.ErrorResponseUtils;
import com.example.campusrepair.util.RequestLogUtils;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.validation.BindException;

import java.util.Map;

/**
 * 全局异常处理：所有异常最终在这里转换成统一响应，并写入 error_log。
 *
 * <p>响应 data 统一包含 errorCode、retryable 和 traceId，前端可直接把 traceId 展示给用户，
 * 运维再用 traceId 在「异常日志」页精确定位服务端堆栈。</p>
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private final ErrorLogService errorLogService;

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ApiResponse<Object>> handleAuth(AuthException e) {
        Map<String, Object> data = buildErrorData(e.getData(), e.getErrorCode(),
                e.getChannel(), e.isRetryable());
        record(e, e.getStatus().value(), e.getErrorCode(), e.getMessage());
        return ResponseEntity.status(e.getStatus())
                .body(ApiResponse.error(e.getCode(), e.getMessage(), data));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Object>> handleValidation(MethodArgumentNotValidException e) {
        String message = fieldErrorMessage(e.getBindingResult(), "请求参数不正确");
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, message);
        return ResponseEntity.badRequest().body(ApiResponse.error(400, message,
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Object>> handleConstraint(ConstraintViolationException e) {
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, e.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.error(400, e.getMessage(),
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> handleIllegalArgument(IllegalArgumentException e) {
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, e.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.error(400, e.getMessage(),
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiResponse<Object>> handleBind(BindException e) {
        String message = fieldErrorMessage(e.getBindingResult(), "请求参数不正确");
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, message);
        return ResponseEntity.badRequest().body(ApiResponse.error(400, message,
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Object>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String message = "参数格式不正确：" + e.getName();
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, message);
        return ResponseEntity.badRequest().body(ApiResponse.error(400, message,
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Object>> handleMissingParam(MissingServletRequestParameterException e) {
        String message = "缺少必要参数：" + e.getParameterName();
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, message);
        return ResponseEntity.badRequest().body(ApiResponse.error(400, message,
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMediaType(HttpMediaTypeNotSupportedException e) {
        String message = "请求类型不被支持：" + e.getContentType();
        record(e, HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(), ErrorCode.REQUEST_FAILED, message);
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(415, message,
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Object>> handleUploadSize(MaxUploadSizeExceededException e) {
        String message = "上传文件过大，请压缩后重试";
        record(e, HttpStatus.PAYLOAD_TOO_LARGE.value(), ErrorCode.REQUEST_FAILED, message);
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResponse.error(413, message,
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Object>> handleDataIntegrity(DataIntegrityViolationException e) {
        log.warn("数据完整性冲突", e);
        String message = "数据已存在或存在关联约束，请检查后重试";
        record(e, HttpStatus.CONFLICT.value(), ErrorCode.REQUEST_FAILED, message);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(409, message,
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Object>> handleResponseStatus(ResponseStatusException e) {
        int status = e.getStatusCode().value();
        String message = e.getReason() == null ? "请求处理失败" : e.getReason();
        record(e, status, ErrorCode.REQUEST_FAILED, message);
        return ResponseEntity.status(e.getStatusCode())
                .body(ApiResponse.error(status, message,
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> handleUnreadable(HttpMessageNotReadableException e) {
        record(e, HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_ERROR, "请求体格式不正确");
        return ResponseEntity.badRequest().body(ApiResponse.error(400, "请求体格式不正确",
                buildErrorData(null, ErrorCode.VALIDATION_ERROR, null, false)));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        String message = "请求方法不被支持：" + e.getMethod();
        record(e, HttpStatus.METHOD_NOT_ALLOWED.value(), ErrorCode.REQUEST_FAILED, message);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(405, message,
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNoResource(NoResourceFoundException e) {
        record(e, HttpStatus.NOT_FOUND.value(), ErrorCode.REQUEST_FAILED, "接口不存在");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(404, "接口不存在",
                        buildErrorData(null, ErrorCode.REQUEST_FAILED, null, false)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleOther(Exception e) {
        log.error("未处理异常", e);
        record(e, HttpStatus.INTERNAL_SERVER_ERROR.value(), ErrorCode.INTERNAL_ERROR,
                "服务器开小差了，请稍后再试");
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "服务器开小差了，请稍后再试",
                        buildErrorData(null, ErrorCode.INTERNAL_ERROR, null, true)));
    }

    private void record(Throwable e, int status, String errorCode, String message) {
        // 把统一异常处理的真实错误码/中文提示挂到请求上，操作日志拦截器可直接复用
        jakarta.servlet.http.HttpServletRequest request = RequestLogUtils.currentRequest();
        if (request != null) {
            request.setAttribute(RequestLogUtils.ATTR_ERROR_CODE, errorCode);
            request.setAttribute(RequestLogUtils.ATTR_ERROR_MESSAGE, message);
        }
        errorLogService.record(e, status, errorCode, message, ErrorLogService.SOURCE_GLOBAL);
    }

    /**
     * 取第一条字段错误并转成中文提示。
     * Spring 类型转换失败（如 page=abc）默认抛英文实现细节，这里统一替换为“参数格式不正确：字段名”。
     */
    private String fieldErrorMessage(org.springframework.validation.BindingResult result, String fallback) {
        return result.getFieldErrors().stream()
                .findFirst()
                .map(error -> {
                    String defaultMessage = error.getDefaultMessage();
                    if (error.isBindingFailure() || defaultMessage == null
                            || defaultMessage.contains("Failed to convert")) {
                        return "参数格式不正确：" + error.getField();
                    }
                    return defaultMessage;
                })
                .orElse(fallback);
    }

    private Map<String, Object> buildErrorData(Object rawData, String errorCode,
                                               String channel, boolean retryable) {
        return ErrorResponseUtils.build(rawData, errorCode, channel, retryable);
    }
}
