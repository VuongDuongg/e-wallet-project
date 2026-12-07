package com.meme.vwallet.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestCorrelationFilterTest {

    private final RequestCorrelationFilter filter = new RequestCorrelationFilter();

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    @DisplayName("Generates UUID X-Request-Id when header is missing and clears MDC after request")
    void generatesRequestIdAndClearsMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/wallets/me");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(RequestCorrelationFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        String headerValue = response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER);
        assertThat(headerValue).isNotBlank();
        assertThat(headerValue).matches("^[0-9a-fA-F-]{36}$");
        assertThat(mdcInsideChain.get()).isEqualTo(headerValue);
        assertThat(MDC.get(RequestCorrelationFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("Preserves valid incoming X-Request-Id header")
    void preservesValidIncomingHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/transfers");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "mobile-req_123.abc");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcInsideChain = new AtomicReference<>();

        FilterChain chain = (req, res) -> mdcInsideChain.set(MDC.get(RequestCorrelationFilter.MDC_KEY));

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER)).isEqualTo("mobile-req_123.abc");
        assertThat(mdcInsideChain.get()).isEqualTo("mobile-req_123.abc");
        assertThat(MDC.get(RequestCorrelationFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("Replaces unsafe or overlong X-Request-Id values with fresh UUID")
    void replacesUnsafeHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "bad\nlog-injection");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        String headerValue = response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER);
        assertThat(headerValue).matches("^[0-9a-fA-F-]{36}$");
        assertThat(MDC.get(RequestCorrelationFilter.MDC_KEY)).isNull();
    }
}
