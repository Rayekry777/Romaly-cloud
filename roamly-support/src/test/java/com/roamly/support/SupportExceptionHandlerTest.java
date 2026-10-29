package com.roamly.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageNotReadableException;

/** 固定JSON无法反序列化时的稳定公开错误契约。 */
class SupportExceptionHandlerTest {
    @Test
    void malformedOrUnknownEnumBodyReturnsValidationFailure() {
        var response = new SupportExceptionHandler().unreadableBody(
                mock(HttpMessageNotReadableException.class));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("VALIDATION_FAILED", response.getBody().code());
    }
}
