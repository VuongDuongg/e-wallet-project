package com.meme.vwallet.config;

import com.meme.vwallet.security.CurrentUser;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.annotation.PostConstruct;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    private static final String SECURITY_SCHEME_NAME = "bearerAuth";

    // Bỏ qua tham số @CurrentUser trên giao diện Swagger vì userId được tự động giải mã từ Bearer JWT
    @PostConstruct
    public void hideCustomPrincipalParameters() {
        SpringDocUtils.getConfig().addAnnotationsToIgnore(CurrentUser.class);
    }

    @Bean
    public OpenAPI vwalletOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("VWallet Core Engine API")
                        .version("v1")
                        .description("Hệ thống RESTful API cho ví điện tử VWallet (Xác thực JWT, Ví, Nạp VNPay, Chuyển tiền P2P, Rút tiền, QR, Thông báo SSE)"))
                .addSecurityItem(new SecurityRequirement().addList(SECURITY_SCHEME_NAME))
                .components(new Components()
                        .addSecuritySchemes(SECURITY_SCHEME_NAME, new SecurityScheme()
                                .name(SECURITY_SCHEME_NAME)
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Nhập JWT Access Token (không cần gõ tiền tố 'Bearer ')")));
    }
}
