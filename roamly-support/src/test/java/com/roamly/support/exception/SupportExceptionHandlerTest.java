package com.roamly.support.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** 固定JSON无法反序列化时的稳定公开错误契约。 */
class SupportExceptionHandlerTest {
    @Test
    void malformedOrUnknownEnumBodyReturnsValidationFailure() {
        var response = new SupportExceptionHandler().unreadableBody(
                mock(HttpMessageNotReadableException.class));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("VALIDATION_FAILED", response.getBody().code());
    }

    @Test
    void missingMultipartFileReturnsMonolithCompatibleBadRequest() {
        var response = new SupportExceptionHandler().missingRequestPart(
                new MissingServletRequestPartException("file"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("INVALID_PARAMETER", response.getBody().code());
        assertEquals("请求参数格式错误或缺失", response.getBody().message());
    }
}
