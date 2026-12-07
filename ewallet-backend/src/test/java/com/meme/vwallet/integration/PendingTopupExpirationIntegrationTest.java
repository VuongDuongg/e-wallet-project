package com.meme.vwallet.integration;

import com.meme.vwallet.dto.response.VnpayIpnResponse;
import com.meme.vwallet.entity.Transaction;
import com.meme.vwallet.entity.Wallet;
import com.meme.vwallet.entity.enums.TransactionStatus;
import com.meme.vwallet.entity.enums.TransactionType;
import com.meme.vwallet.repository.TransactionRepository;
import com.meme.vwallet.repository.WalletRepository;
import com.meme.vwallet.service.payment.PaymentService;
import com.meme.vwallet.service.payment.VnpayService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class PendingTopupExpirationIntegrationTest {

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private VnpayService vnpayService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private WalletRepository walletRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private RedisTemplate<String, Object> redisTemplate;

    @AfterEach
    void cleanUp() {
        transactionRepository.deleteAll();
    }

    @Test
    @DisplayName("Expires only PENDING TOPUP transactions older than TTL and blocks subsequent IPN credit")
    void expireStalePendingTopups_marksOnlyExpiredTopupFailedAndBlocksIpn() {
        Wallet systemWallet = walletRepository.findById(1L).orElseThrow();
        Wallet userWallet = walletRepository.findById(2L).orElseThrow();
        long initialBalance = userWallet.getBalance();

        Transaction expiredTopup = transactionRepository.save(Transaction.builder()
                .idempotencyKey("EXP_TOPUP_" + System.nanoTime())
                .senderWallet(systemWallet)
                .receiverWallet(userWallet)
                .amount(100_000L)
                .type(TransactionType.TOPUP)
                .status(TransactionStatus.PENDING)
                .description("Stale topup")
                .build());

        Transaction freshTopup = transactionRepository.save(Transaction.builder()
                .idempotencyKey("FRESH_TOPUP_" + System.nanoTime())
                .senderWallet(systemWallet)
                .receiverWallet(userWallet)
                .amount(100_000L)
                .type(TransactionType.TOPUP)
                .status(TransactionStatus.PENDING)
                .description("Fresh topup")
                .build());

        Transaction oldTransfer = transactionRepository.save(Transaction.builder()
                .idempotencyKey("OLD_P2P_" + System.nanoTime())
                .senderWallet(userWallet)
                .receiverWallet(systemWallet)
                .amount(50_000L)
                .type(TransactionType.P2P_TRANSFER)
                .status(TransactionStatus.PENDING)
                .description("Non-topup pending")
                .build());

        Instant fortyFiveMinutesAgo = Instant.now().minus(45, ChronoUnit.MINUTES);
        jdbcTemplate.update("UPDATE transactions SET created_at = ? WHERE id IN (?, ?)",
                Timestamp.from(fortyFiveMinutesAgo), expiredTopup.getId(), oldTransfer.getId());

        int expiredCount = paymentService.expireStalePendingTopups();
        assertThat(expiredCount).isEqualTo(1);

        assertThat(transactionRepository.findById(expiredTopup.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.FAILED);
        assertThat(transactionRepository.findById(freshTopup.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.PENDING);
        assertThat(transactionRepository.findById(oldTransfer.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.PENDING);

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", String.valueOf(expiredTopup.getId()));
        params.put("vnp_Amount", "10000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionNo", "LATE_IPN_999");
        params.put("vnp_SecureHash", sign(params));

        VnpayIpnResponse ipnResponse = paymentService.processWebhook(params);
        assertThat(ipnResponse.getRspCode()).isEqualTo("02");
        assertThat(walletRepository.findById(2L).orElseThrow().getBalance()).isEqualTo(initialBalance);
    }

    private String sign(Map<String, String> params) {
        StringBuilder data = new StringBuilder();
        params.keySet().stream().sorted().forEach(k -> {
            if (data.length() > 0) {
                data.append('&');
            }
            data.append(k).append('=').append(params.get(k));
        });
        return vnpayService.hmacSHA512(vnpayService.getHashSecret(), data.toString());
    }
}
