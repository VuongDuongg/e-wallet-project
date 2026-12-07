package com.meme.vwallet.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bộ lọc gắn mã truy vết X-Request-Id và đẩy vào SLF4J MDC (requestId) cho từng HTTP request,
 * giúp gom toàn bộ log của cùng một giao dịch khi debug hoặc vận hành.
 */
@Component
public class RequestCorrelationFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[a-zA-Z0-9._-]{1,64}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = resolveRequestId(request.getHeader(REQUEST_ID_HEADER));
        String previousMdc = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, requestId);
        // Phải gán response header trước khi cho request đi tiếp để tránh bị mất nếu response được flush/commit sớm
        response.setHeader(REQUEST_ID_HEADER, requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // Khôi phục hoặc xóa MDC để tránh rò rỉ dữ liệu thread-local sang request kế tiếp trên Tomcat thread pool
            if (previousMdc != null) {
                MDC.put(MDC_KEY, previousMdc);
            } else {
                MDC.remove(MDC_KEY);
            }
        }
    }

    // Chỉ chấp nhận ký tự an toàn [a-zA-Z0-9._-] để chống tấn công chèn dòng giả vào file log (log forging)
    private String resolveRequestId(String headerValue) {
        if (headerValue != null) {
            String trimmed = headerValue.trim();
            if (SAFE_REQUEST_ID.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        return UUID.randomUUID().toString();
    }
}
