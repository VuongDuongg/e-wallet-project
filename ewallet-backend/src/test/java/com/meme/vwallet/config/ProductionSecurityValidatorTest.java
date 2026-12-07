package com.meme.vwallet.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSecurityValidatorTest {

    private static final String VALID_JWT = "prod-jwt-secret-key-with-at-least-32-bytes-entropy-01";
    private static final String VALID_QR = "prod-qr-secret-key-with-at-least-32-bytes-entropy-02";
    private static final String VALID_VNPAY = "prod-vnpay-hash-secret-at-least-32-chars-entropy-03";
    private static final String VALID_TMN = "PRODTMN9";
    private static final List<String> VALID_ORIGINS = List.of("https://app.vwallet.example.com");

    @Test
    @DisplayName("Passes when all production secrets, VNPay credentials, and CORS origins are strong and non-default")
    void validProdConfig_passes() {
        ProductionSecurityValidator validator = new ProductionSecurityValidator(
                VALID_JWT, VALID_QR, VALID_VNPAY, VALID_TMN, VALID_ORIGINS
        );

        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Fails fast when dev fallback JWT_SECRET is used in prod profile")
    void devJwtSecret_throwsIllegalStateException() {
        ProductionSecurityValidator validator = new ProductionSecurityValidator(
                ProductionSecurityValidator.DEV_JWT_SECRET,
                VALID_QR,
                VALID_VNPAY,
                VALID_TMN,
                VALID_ORIGINS
        );

        assertThatThrownBy(validator::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    @DisplayName("Fails fast when dev fallback QR_SECRET or short secret is used in prod profile")
    void devOrShortQrSecret_throwsIllegalStateException() {
        ProductionSecurityValidator devQr = new ProductionSecurityValidator(
                VALID_JWT,
                ProductionSecurityValidator.DEV_QR_SECRET,
                VALID_VNPAY,
                VALID_TMN,
                VALID_ORIGINS
        );
        assertThatThrownBy(devQr::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("QR_SECRET");

        ProductionSecurityValidator shortJwt = new ProductionSecurityValidator(
                "too-short-secret",
                VALID_QR,
                VALID_VNPAY,
                VALID_TMN,
                VALID_ORIGINS
        );
        assertThatThrownBy(shortJwt::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    @Test
    @DisplayName("Fails fast when VNPay default dev credentials or wildcard CORS origin are configured in prod")
    void devVnpayOrWildcardCors_throwsIllegalStateException() {
        ProductionSecurityValidator devVnpay = new ProductionSecurityValidator(
                VALID_JWT,
                VALID_QR,
                ProductionSecurityValidator.DEV_VNPAY_SECRET,
                ProductionSecurityValidator.DEV_VNPAY_TMN_CODE,
                VALID_ORIGINS
        );
        assertThatThrownBy(devVnpay::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VNPAY");

        ProductionSecurityValidator wildcardCors = new ProductionSecurityValidator(
                VALID_JWT,
                VALID_QR,
                VALID_VNPAY,
                VALID_TMN,
                List.of("*")
        );
        assertThatThrownBy(wildcardCors::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CORS_ALLOWED_ORIGINS");
    }
}
