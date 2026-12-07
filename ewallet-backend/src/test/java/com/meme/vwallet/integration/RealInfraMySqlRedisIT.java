package com.meme.vwallet.integration;

import com.meme.vwallet.dto.request.PinSetupRequest;
import com.meme.vwallet.dto.request.RegisterRequest;
import com.meme.vwallet.dto.request.TransferRequest;
import com.meme.vwallet.dto.response.AuthResponse;
import com.meme.vwallet.dto.response.TransferResponse;
import com.meme.vwallet.entity.Wallet;
import com.meme.vwallet.repository.WalletRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "management.health.redis.enabled=true",
        "spring.jpa.show-sql=false"
})
@Testcontainers(disabledWithoutDocker = true)
class RealInfraMySqlRedisIT {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
            .withDatabaseName("vwallet")
            .withUsername("vwallet_user")
            .withPassword("vwallet_password");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private WalletRepository walletRepository;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Real MySQL 8 + Flyway + Redis 7 supports health probe, P2P transfer, and Redis idempotency")
    void realMySqlAndRedis_executesTransferAndCachesReceipt() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("UP")));

        String uniquePhone = "09" + String.format("%08d", System.nanoTime() % 100_000_000L);
        MvcResult regResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(RegisterRequest.builder()
                                .phoneNumber(uniquePhone)
                                .fullName("Real Infra User")
                                .password("Password123!")
                                .build())))
                .andExpect(status().isCreated())
                .andReturn();
        AuthResponse senderAuth = objectMapper.readValue(regResult.getResponse().getContentAsString(), AuthResponse.class);

        mockMvc.perform(post("/api/v1/users/pin")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderAuth.getAccessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(PinSetupRequest.builder()
                                .pin("123456")
                                .confirmPin("123456")
                                .build())))
                .andExpect(status().isOk());

        Wallet senderWallet = walletRepository.findByUserId(senderAuth.getUserId()).orElseThrow();
        senderWallet.setBalance(500_000L);
        walletRepository.save(senderWallet);

        long receiverBefore = walletRepository.findById(3L).orElseThrow().getBalance();
        String idempKey = "real-it-" + UUID.randomUUID();
        TransferRequest transferReq = TransferRequest.builder()
                .receiverPhone("0987654321")
                .amount(120_000L)
                .pin("123456")
                .description("Testcontainers real MySQL+Redis check")
                .build();

        MvcResult firstTx = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderAuth.getAccessToken())
                        .header("Idempotency-Key", idempKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferReq)))
                .andExpect(status().isOk())
                .andReturn();
        TransferResponse firstResp = objectMapper.readValue(firstTx.getResponse().getContentAsString(), TransferResponse.class);

        MvcResult replayTx = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderAuth.getAccessToken())
                        .header("Idempotency-Key", idempKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferReq)))
                .andExpect(status().isOk())
                .andReturn();
        TransferResponse replayResp = objectMapper.readValue(replayTx.getResponse().getContentAsString(), TransferResponse.class);

        assertThat(replayResp.getTransactionId()).isEqualTo(firstResp.getTransactionId());
        assertThat(walletRepository.findById(senderWallet.getId()).orElseThrow().getBalance()).isEqualTo(380_000L);
        assertThat(walletRepository.findById(3L).orElseThrow().getBalance()).isEqualTo(receiverBefore + 120_000L);
        assertThat(redisTemplate.hasKey("idemp:transfer:" + senderAuth.getUserId() + ":" + idempKey)).isTrue();
    }
}
