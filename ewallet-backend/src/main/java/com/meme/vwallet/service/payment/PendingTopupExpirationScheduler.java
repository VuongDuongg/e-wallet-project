package com.meme.vwallet.service.payment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically transitions stale PENDING VNPay TOPUP transactions past their payment window to FAILED.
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
