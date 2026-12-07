package com.meme.vwallet.service;

import com.meme.vwallet.service.payment.PaymentService;
import com.meme.vwallet.service.payment.PendingTopupExpirationScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PendingTopupExpirationSchedulerTest {

    @Mock
    private PaymentService paymentService;

    @InjectMocks
    private PendingTopupExpirationScheduler scheduler;

    @Test
    @DisplayName("Delegates cleanup trigger to PaymentService.expireStalePendingTopups")
    void runCleanup_delegatesToPaymentService() {
        when(paymentService.expireStalePendingTopups()).thenReturn(2);

        scheduler.runCleanup();

        verify(paymentService).expireStalePendingTopups();
    }

    @Test
    @DisplayName("Catches transient runtime exceptions so scheduler loop never dies silently")
    void runCleanup_swallowsTransientExceptions() {
        when(paymentService.expireStalePendingTopups()).thenThrow(new RuntimeException("DB lock timeout"));

        assertThatCode(() -> scheduler.runCleanup()).doesNotThrowAnyException();
        verify(paymentService).expireStalePendingTopups();
    }
}
