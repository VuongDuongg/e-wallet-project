package com.meme.vwallet.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Chốt kiểm tra fail-fast khi khởi động ở profile "prod":
 * chặn ngay ứng dụng nếu thiếu khóa bí mật, độ dài < 32 bytes, dùng khóa dev mặc định hoặc cấu hình CORS '*'.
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
            throw new IllegalStateException("Không thể khởi động môi trường prod: VNPAY_TMN_CODE không được để trống hoặc dùng giá trị dev mặc định");
        }

        if (corsAllowedOrigins == null || corsAllowedOrigins.isEmpty()
                || corsAllowedOrigins.stream().allMatch(String::isBlank)
                || corsAllowedOrigins.stream().anyMatch(origin -> "*".equals(origin.trim()))) {
            throw new IllegalStateException("Không thể khởi động môi trường prod: CORS_ALLOWED_ORIGINS phải khai báo domain cụ thể (cấm dùng wildcard '*')");
        }
    }

    private void validateSecret(String name, String value, String devDefault) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Không thể khởi động môi trường prod: phải cấu hình " + name);
        }
        String trimmed = value.trim();
        if (devDefault.equals(trimmed)) {
            throw new IllegalStateException("Không thể khởi động môi trường prod: " + name + " không được dùng khóa mặc định của môi trường dev");
        }
        if (trimmed.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("Không thể khởi động môi trường prod: " + name + " phải có độ dài tối thiểu " + MIN_SECRET_LENGTH + " bytes");
        }
    }
}
