package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 退款代申请和重试在MVC绑定之前执行管理员账号门禁，具体权限留在Service。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class AdminRefundBusinessFilter extends OncePerRequestFilter {
    private final FinanceAdminAuthorityService authority;
    private final JsonMapper json;
    public AdminRefundBusinessFilter(FinanceAdminAuthorityService authority, JsonMapper json) {
        this.authority = authority; this.json = json;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !request.getRequestURI().matches(
                "/v1/admin/refunds(?:/[^/]+/retry)?");
    }
    @Override protected void doFilterInternal(HttpServletRequest request,
            HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        try { authority.businessAccess(request); chain.doFilter(request, response); }
        catch (FinanceBusinessException exception) {
            response.setStatus(exception.status());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType("application/json");
            response.getWriter().write(json.writeValueAsString(
                    FinanceErrorResult.of(exception.code(), exception.getMessage())));
        }
    }
}
