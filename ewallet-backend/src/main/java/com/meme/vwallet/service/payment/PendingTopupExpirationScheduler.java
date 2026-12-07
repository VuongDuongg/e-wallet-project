package com.meme.vwallet.service.payment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Tác vụ nền định kỳ chuyển các lệnh nạp VNPay PENDING quá hạn sang trạng thái FAILED.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingTopupExpirationScheduler {

    private final PaymentService paymentService;

    @Scheduled(fixedDelayString = "${vwallet.topup.cleanup-interval-ms:300000}")
    public void runCleanup() {
        try {
            paymentService.expireStalePendingTopups();
        } catch (Exception ex) {
            log.error("Scheduled pending topup expiration failed: {}", ex.getMessage(), ex);
        }
    }
}
