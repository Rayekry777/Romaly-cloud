package com.roamly.finance.exception;

import com.roamly.finance.controller.MerchantRefundQueryController;
import com.roamly.finance.result.FinanceErrorResult;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 仅为商户售后查询恢复单体的参数格式错误契约。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = MerchantRefundQueryController.class)
public class MerchantRefundQueryExceptionHandler {
    /** 缺失、类型转换及方法参数约束失败统一返回单体错误码。 */
    @ExceptionHandler({MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class})
    public ResponseEntity<FinanceErrorResult> invalidParameter(Exception exception) {
        return ResponseEntity.badRequest()
                .body(FinanceErrorResult.of("INVALID_PARAMETER", "请求参数格式错误或缺失"));
    }
}
