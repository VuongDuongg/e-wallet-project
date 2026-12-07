package com.meme.vwallet.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Fails fast on startup in the "prod" profile if critical cryptographic keys,
 * payment credentials, or CORS origins are missing, too short, or still using dev defaults.
 */
@Component
@Profile("prod")
public class ProductionSecurityValidator implements InitializingBean {

    public static final String DEV_JWT_SECRET =
            "dGhpc19pc19hX3Zlcnlfc2VjdXJlXzI1Nl9iaXRfc2VjcmV0X2tleV9mb3JfdndhbGxldF9kZXYh";
    public static final String DEV_QR_SECRET =
            "dGhpc19pc19hX3Zlcnlfc2VjdXJlXzI1Nl9iaXRfcXJfZGV2X3NlY3JldF9rZXkh";
    public static final String DEV_VNPAY_SECRET = "SECRETKEY1234567890123456789012";
    public static final String DEV_VNPAY_TMN_CODE = "VWALLET1";
    private static final int MIN_SECRET_LENGTH = 32;

    private final String jwtSecret;
    private final String qrSecret;
    private final String vnpayHashSecret;
    private final String vnpayTmnCode;
    private final List<String> corsAllowedOrigins;

    public ProductionSecurityValidator(
            @Value("${vwallet.jwt.secret:}") String jwtSecret,
            @Value("${vwallet.qr.secret:}") String qrSecret,
            @Value("${vnpay.hash-secret:}") String vnpayHashSecret,
            @Value("${vnpay.tmn-code:}") String vnpayTmnCode,
            @Value("${vwallet.cors.allowed-origins:}") List<String> corsAllowedOrigins
    ) {
        this.jwtSecret = jwtSecret;
        this.qrSecret = qrSecret;
        this.vnpayHashSecret = vnpayHashSecret;
        this.vnpayTmnCode = vnpayTmnCode;
        this.corsAllowedOrigins = corsAllowedOrigins;
    }

    @Override
    public void afterPropertiesSet() {
        validateSecret("JWT_SECRET", jwtSecret, DEV_JWT_SECRET);
        validateSecret("QR_SECRET", qrSecret, DEV_QR_SECRET);
        validateSecret("VNPAY_HASH_SECRET", vnpayHashSecret, DEV_VNPAY_SECRET);

        if (vnpayTmnCode == null || vnpayTmnCode.isBlank() || DEV_VNPAY_TMN_CODE.equals(vnpayTmnCode.trim())) {
            throw new IllegalStateException("Production startup blocked: VNPAY_TMN_CODE must not be blank or default dev value");
        }

        if (corsAllowedOrigins == null || corsAllowedOrigins.isEmpty()
                || corsAllowedOrigins.stream().allMatch(String::isBlank)
                || corsAllowedOrigins.stream().anyMatch(origin -> "*".equals(origin.trim()))) {
            throw new IllegalStateException("Production startup blocked: CORS_ALLOWED_ORIGINS must specify explicit origins (wildcard '*' is forbidden)");
        }
    }

    private void validateSecret(String name, String value, String devDefault) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Production startup blocked: " + name + " must be configured");
        }
        String trimmed = value.trim();
        if (devDefault.equals(trimmed)) {
            throw new IllegalStateException("Production startup blocked: " + name + " must not use the default development secret");
        }
        if (trimmed.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("Production startup blocked: " + name + " must be at least " + MIN_SECRET_LENGTH + " bytes long");
        }
    }
}
