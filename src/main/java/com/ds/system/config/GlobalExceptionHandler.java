package com.ds.system.config;

import com.ds.system.data.OrderStore;
import com.ds.system.data.ReturnStore;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理:统一错误结构 {"detail": "..."},与 Python 版 FastAPI 的 HTTPException
 * 响应体完全一致——前端读 data.detail 即可展示,无需区分框架。
 *
 * <p>映射规则:
 * <ul>
 *   <li>数据层"不存在"异常 → 404(订单 / 售后单);</li>
 *   <li>业务校验失败(IllegalArgumentException / IllegalStateException)→ 400,
 *       消息即数据层/路由层给出的可读原因;
 *       (被 Spring Data 翻译成 InvalidDataAccessApiUsageException 的也还原为 400,
 *       见 handleTranslatedBusiness);</li>
 *   <li>@Valid 校验失败 → 400,取第一条字段错误消息;</li>
 *   <li>请求体非法 JSON → 400;</li>
 *   <li>ResponseStatusException(如登录失败 401)→ 按原状态码返回;</li>
 *   <li>其余未预期异常 → 500,堆栈只进日志,绝不返回给客户端。</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(OrderStore.OrderNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleOrderNotFound(OrderStore.OrderNotFoundException e) {
        return detail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(ReturnStore.ApplicationNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleApplicationNotFound(
            ReturnStore.ApplicationNotFoundException e) {
        return detail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
        return detail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /**
     * 兜底:业务异常被 Spring Data 翻译过的情况。
     *
     * <p>{@code @Repository} 标注的 Bean 会被 Spring Data 的
     * {@code PersistenceExceptionTranslationInterceptor} 代理,它把
     * {@code IllegalArgumentException}/{@code IllegalStateException} 包装成
     * {@code InvalidDataAccessApiUsageException}——于是上面的 400 规则失配,
     * 业务校验错误(例如"用户名已存在")退化成 500。
     *
     * <p>主修法是纯内存 Store 改用 {@code @Component}(不触发持久层代理);
     * 本处理器是第二道防线:万一将来新增 {@code @Repository} Bean 抛业务异常,
     * 仍能还原为 400 而不是 500。
     */
    @ExceptionHandler(InvalidDataAccessApiUsageException.class)
    public ResponseEntity<Map<String, Object>> handleTranslatedBusiness(
            InvalidDataAccessApiUsageException e) {
        Throwable cause = e.getCause();
        if (cause instanceof IllegalArgumentException || cause instanceof IllegalStateException) {
            log.debug("[异常] 业务异常经持久层翻译后还原 | 原因={}", cause.getMessage());
            return detail(HttpStatus.BAD_REQUEST, cause.getMessage());
        }
        // 确实是持久层用法问题(非业务异常)→ 交给 500 兜底,但保留可读信息
        log.error("[异常] 持久层 API 误用 | {}", e.toString(), e);
        return detail(HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误,请稍后重试");
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException e) {
        // 终态防回退等业务规则错误 → 400 带原因
        return detail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        String message = fieldError == null ? "请求参数校验失败" : fieldError.getDefaultMessage();
        return detail(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleNotReadable(HttpMessageNotReadableException e) {
        return detail(HttpStatus.BAD_REQUEST, "请求体不是合法 JSON 或字段类型不符: " + e.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException e) {
        String message = e.getReason() == null || e.getReason().isBlank()
                ? "请求处理失败" : e.getReason();
        return detail(HttpStatus.valueOf(e.getStatusCode().value()), message);
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<Map<String, Object>> handleNotFound(Exception e) {
        // 路径不存在(如已下线的旧 REST 工具端点)→ 404,而非默认 500。
        // NoResourceFoundException:Spring 6.1 静态资源处理器对未知路径抛的类型
        // (spring.mvc.throw-exception-if-no-handler-found=true 时的主要形态)。
        String path = e instanceof NoHandlerFoundException nhfe
                ? nhfe.getRequestURL()
                : e.getMessage();
        return detail(HttpStatus.NOT_FOUND, "接口不存在: " + path);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        // 未预期异常:堆栈只进日志,客户端只看到规范化的错误结构
        log.error("[异常] 未预期的服务器错误 | {}", e.toString(), e);
        return detail(HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误,请稍后重试");
    }

    private static ResponseEntity<Map<String, Object>> detail(HttpStatus status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("detail", message == null || message.isBlank() ? status.getReasonPhrase() : message);
        return ResponseEntity.status(status).body(body);
    }
}
