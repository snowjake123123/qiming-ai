package com.qiming.ai.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.UUID;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常同时返回真实 HTTP 状态码（响应体结构不变，仍为 {code,message,data}）：
     * 401 / 403 / 404 原样映射，其余按客户端错误 400 或服务端错误 500 返回
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBiz(BizException e) {
        return ResponseEntity.status(toHttpStatus(e.getCode()))
                .body(Result.fail(e.getCode(), e.getMessage()));
    }

    private HttpStatus toHttpStatus(int code) {
        switch (code) {
            case 401, 4010:
                return HttpStatus.UNAUTHORIZED;
            case 403, 4030, 4031, 4032:
                return HttpStatus.FORBIDDEN;
            case 4001:
                return HttpStatus.BAD_REQUEST;
            case 404:
                return HttpStatus.NOT_FOUND;
            default:
                // 4xxx 业务码按客户端错误返回，避免 4001 这类编码被当成 5xx
                if (code >= 4000 && code < 5000) {
                    return HttpStatus.BAD_REQUEST;
                }
                return code >= 500 ? HttpStatus.INTERNAL_SERVER_ERROR : HttpStatus.BAD_REQUEST;
        }
    }

    /**
     * 参数校验失败：返回真实 HTTP 400，文案取 DTO 上的中文 message（未写时兜底翻译英文默认提示）
     */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<Result<Void>> handleValid(BindException e) {
        String raw = e.getBindingResult().getAllErrors().stream()
                .findFirst()
                .map(ObjectError::getDefaultMessage)
                .orElse(null);
        log.warn("参数校验失败: {}", raw);
        return badRequest(localize(raw));
    }

    /**
     * 校验文案中文化：DTO 写了 message 直接用，没写时把 Hibernate Validator 的英文默认提示翻成中文
     */
    private String localize(String message) {
        if (message == null || message.isBlank()) {
            return "请填写必填项";
        }
        String text = message.trim();
        // 已带中文的（DTO 上手工写的 message）直接使用，不再加工
        if (text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
            return text;
        }
        String lower = text.toLowerCase();
        if (lower.contains("must not be blank") || lower.contains("must not be empty")
                || lower.contains("must not be null") || lower.contains("may not be null")
                || lower.contains("must not be")) {
            return "请填写必填项";
        }
        if (lower.contains("size must be")) {
            return "内容长度不符合要求";
        }
        if (lower.contains("must be") || lower.contains("should be")) {
            return "参数格式不正确";
        }
        return "参数不合法";
    }

    /**
     * 客户端传参问题统一按真实 HTTP 400 返回，不当作服务端异常，避免前端提示「服务异常」
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleUnreadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败: {}", e.getMessage());
        String detail = e.getMessage() == null ? "" : e.getMessage();
        // 空请求体单独提示，便于登录等场景直接告诉用户该填什么
        return badRequest(detail.contains("Required request body is missing")
                ? "请求体不能为空" : "请求参数格式不正确");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return badRequest("参数 " + e.getName() + " 类型不正确");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        return badRequest("缺少参数 " + e.getParameterName());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethod(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(Result.fail(405, "接口不支持该请求方式"));
    }

    /**
     * 未知接口返回真实 HTTP 404：此前用 200 包裹 code=404，Network 与监控都看不到失败
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNotFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.fail(404, "接口不存在"));
    }

    /**
     * 数据库约束类错误（字段超长、唯一键冲突）属于客户端输入问题，统一按 400 返回，
     * 不把 SQL、表名、字段名与 Mapper 路径透给前端。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Result<Void>> handleDataIntegrity(DataIntegrityViolationException e) {
        log.warn("数据约束校验失败: {}", e.getMostSpecificCause() == null
                ? e.getMessage() : e.getMostSpecificCause().getMessage());
        String detail = e.getMostSpecificCause() == null ? "" : String.valueOf(e.getMostSpecificCause().getMessage());
        String lower = detail.toLowerCase();
        if (lower.contains("too long") || lower.contains("value too long") || lower.contains("data too long")) {
            return badRequest("填写内容过长，请缩短后重试");
        }
        if (lower.contains("duplicate") || lower.contains("unique") || lower.contains("duplicate key")) {
            return badRequest("数据已存在，请勿重复提交");
        }
        return badRequest("数据格式不正确，请检查后重试");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception e) {
        // 错误编号用于日志检索；响应体不再返回异常原文，避免泄漏包名、SQL 与表结构
        String traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        log.error("unexpected error traceId={}", traceId, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(500, "服务异常，请稍后重试（错误编号 " + traceId + "）"));
    }

    /** 400 统一出口：HTTP 状态与响应体 code 都保持 400，不再被 200 包裹 */
    private ResponseEntity<Result<Void>> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Result.fail(400, message));
    }
}
