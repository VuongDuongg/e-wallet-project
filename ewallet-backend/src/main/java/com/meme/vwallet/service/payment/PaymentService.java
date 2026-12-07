package com.meme.vwallet.service.payment;

import com.meme.vwallet.service.ledger.LedgerService;
import com.meme.vwallet.service.user.UserService;

import com.meme.vwallet.dto.request.TopupRequest;
import com.meme.vwallet.dto.response.TopupResponse;
import com.meme.vwallet.dto.response.TransactionResponse;
import com.meme.vwallet.dto.response.VnpayIpnResponse;
import com.meme.vwallet.dto.response.WalletResponse;
import com.meme.vwallet.entity.Transaction;
import com.meme.vwallet.entity.User;
import com.meme.vwallet.entity.Wallet;
import com.meme.vwallet.entity.enums.TransactionStatus;
import com.meme.vwallet.entity.enums.TransactionType;
import com.meme.vwallet.entity.enums.WalletStatus;
import com.meme.vwallet.event.TransactionCompletedEvent;
import com.meme.vwallet.exception.UserLockedException;
import com.meme.vwallet.exception.WalletException;
import com.meme.vwallet.repository.TransactionRepository;
import com.meme.vwallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final Long SYSTEM_WALLET_ID = 1L;

    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;
    private final UserService userService;
    private final LedgerService ledgerService;
    private final VnpayService vnpayService;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${vwallet.topup.min-amount:10000}")
    private long minTopupAmount = 10_000L;

    @Value("${vwallet.topup.max-amount:50000000}")
    private long maxTopupAmount = 50_000_000L;

    @Value("${vwallet.topup.pending-ttl-minutes:30}")
    private long pendingTopupTtlMinutes = 30L;

    /**
     * Pha 1 (Nạp tiền VNPay): Tạo giao dịch TOPUP ở trạng thái PENDING và sinh URL thanh toán có chữ ký HMAC-SHA512.
     */
    @Transactional
    public TopupResponse initiateTopup(Long userId, TopupRequest request, String clientIp) {
        if (request == null || request.getAmount() == null
                || request.getAmount() < minTopupAmount || request.getAmount() > maxTopupAmount) {
            throw new IllegalArgumentException(
                    "Số tiền nạp phải nằm trong khoảng từ " + minTopupAmount + " đến " + maxTopupAmount + " VND"
            );
        }

        User user = userService.findById(userId);
        if (!"ACTIVE".equals(user.getStatus())) {
            throw new UserLockedException("Tài khoản người dùng đã bị khóa");
        }

        Wallet systemWallet = walletRepository.findById(SYSTEM_WALLET_ID)
                .orElseThrow(() -> new WalletException("Không tìm thấy ví hệ thống"));

        Wallet userWallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new WalletException("Không tìm thấy ví của người dùng"));

        if (userWallet.getStatus() != WalletStatus.ACTIVE) {
            throw new WalletException("Ví người dùng không ở trạng thái hoạt động: " + userWallet.getStatus());
        }

        String idempotencyKey = "TOPUP_" + System.currentTimeMillis() + "_" + userId + "_" + UUID.randomUUID().toString().substring(0, 8);
        String description = request.getDescription() != null && !request.getDescription().isBlank()
                ? request.getDescription()
                : "Nạp tiền vào ví qua VNPay";

        Transaction tx = Transaction.builder()
                .idempotencyKey(idempotencyKey)
                .senderWallet(systemWallet)
                .receiverWallet(userWallet)
                .amount(request.getAmount())
                .type(TransactionType.TOPUP)
                .status(TransactionStatus.PENDING)
                .description(description)
                .build();
        tx = transactionRepository.save(tx);

        String orderInfo = "Topup wallet transaction " + tx.getId();
        String paymentUrl = vnpayService.createPaymentUrl(tx.getId(), request.getAmount(), orderInfo, clientIp);

        return TopupResponse.builder()
                .transactionId(tx.getId())
                .paymentUrl(paymentUrl)
                .build();
    }

    /**
     * Pha 2 (VNPay IPN Webhook): Xác thực 5 bước nghiêm ngặt (chữ ký, khóa dòng giao dịch,
     * đúng loại TOPUP & chưa chốt, đối soát số tiền * 100) trước khi cộng tiền ví và ghi sổ cái kép.
     */
    @Transactional
    public VnpayIpnResponse processWebhook(Map<String, String> params) {
        log.info("Processing VNPay webhook IPN callback: {}", params);

        // Bước 1: Kiểm tra chữ ký HMAC-SHA512 bằng so sánh constant-time
        if (!vnpayService.verifySignature(params)) {
            log.warn("VNPay IPN signature verification failed");
            return VnpayIpnResponse.invalidChecksum();
        }

        // Bước 2: Khóa dòng giao dịch (FOR UPDATE) để chặn hai IPN bắn cùng lúc xử lý trùng
        String txnRefStr = params.get("vnp_TxnRef");
        if (txnRefStr == null || txnRefStr.isBlank()) {
            log.warn("Missing vnp_TxnRef in IPN");
            return VnpayIpnResponse.orderNotFound();
        }

        Long txId;
        try {
            txId = Long.parseLong(txnRefStr.trim());
        } catch (NumberFormatException e) {
            log.warn("Invalid vnp_TxnRef format: {}", txnRefStr);
            return VnpayIpnResponse.orderNotFound();
        }

        Optional<Transaction> txOpt = transactionRepository.findByIdForUpdate(txId);
        if (txOpt.isEmpty()) {
            log.warn("Transaction not found for id: {}", txId);
            return VnpayIpnResponse.orderNotFound();
        }
        Transaction tx = txOpt.get();

        // Bước 2b: Chỉ cho phép xử lý webhook trên giao dịch nạp tiền TOPUP (chặn giả mạo P2P/WITHDRAW)
        if (tx.getType() != TransactionType.TOPUP) {
            log.warn("Rejected VNPay IPN for non-TOPUP transaction id={}, type={}", txId, tx.getType());
            return VnpayIpnResponse.orderNotFound();
        }

        // Bước 3: Kiểm tra idempotency / trạng thái kết thúc (không bao giờ mở lại COMPLETED hoặc FAILED)
        if (tx.getStatus() == TransactionStatus.COMPLETED) {
            log.info("Transaction {} already completed, returning idempotent success", txId);
            return VnpayIpnResponse.orderAlreadyConfirmed();
        }
        if (tx.getStatus() != TransactionStatus.PENDING) {
            log.warn("Transaction {} already finalized with status={}, ignoring IPN replay", txId, tx.getStatus());
            return new VnpayIpnResponse("02", "Order already finalized");
        }

        // Bước 4: Đối soát số tiền chính xác (đơn vị VNPay nhân 100 so với VND, dùng multiplyExact chống tràn số)
        String vnpAmountStr = params.get("vnp_Amount");
        long vnpAmount = -1L;
        try {
            if (vnpAmountStr != null && !vnpAmountStr.isBlank()) {
                vnpAmount = Long.parseLong(vnpAmountStr.trim());
            }
        } catch (NumberFormatException e) {
            vnpAmount = -1L;
        }

        long expectedVnpAmount;
        try {
            expectedVnpAmount = Math.multiplyExact(tx.getAmount(), 100L);
        } catch (ArithmeticException ex) {
            expectedVnpAmount = -1L;
        }

        if (vnpAmount < 0 || expectedVnpAmount < 0 || vnpAmount != expectedVnpAmount) {
            log.warn("Amount mismatch for transaction {}: expected {}, received {}", txId, expectedVnpAmount, vnpAmount);
            tx.setStatus(TransactionStatus.FAILED);
            transactionRepository.save(tx);
            return new VnpayIpnResponse("04", "Invalid Amount");
        }

        // Bước 5: Ghi nhận kết quả thanh toán từ cổng VNPay; nếu "00" thì khóa 2 ví theo thứ tự min/max để cộng tiền
        String responseCode = params.get("vnp_ResponseCode");
        String transactionNo = params.get("vnp_TransactionNo");

        if ("00".equals(responseCode)) {
            Long sysWalletId = tx.getSenderWalletId();
            Long userWalletId = tx.getReceiverWalletId();

            Long firstId = Math.min(sysWalletId, userWalletId);
            Long secondId = Math.max(sysWalletId, userWalletId);

            Wallet firstLocked = walletRepository.findByIdForUpdate(firstId)
                    .orElseThrow(() -> new WalletException("Không tìm thấy ví: " + firstId));
            Wallet secondLocked = walletRepository.findByIdForUpdate(secondId)
                    .orElseThrow(() -> new WalletException("Không tìm thấy ví: " + secondId));

            Wallet lockedSysWallet = sysWalletId.equals(firstId) ? firstLocked : secondLocked;
            Wallet lockedUserWallet = userWalletId.equals(firstId) ? firstLocked : secondLocked;

            if (lockedUserWallet.getStatus() != WalletStatus.ACTIVE) {
                log.warn("Cannot credit inactive wallet {} for top-up transaction {}", userWalletId, txId);
                tx.setStatus(TransactionStatus.FAILED);
                tx.setExternalRef(transactionNo);
                transactionRepository.save(tx);
                return new VnpayIpnResponse("99", "Ví người dùng không ở trạng thái hoạt động");
            }

            ledgerService.executeDoubleEntry(tx, lockedSysWallet, lockedUserWallet, tx.getAmount());

            tx.setStatus(TransactionStatus.COMPLETED);
            tx.setExternalRef(transactionNo);
            transactionRepository.save(tx);

            User receiverUser = lockedUserWallet.getUser();
            Long receiverUserId = receiverUser != null ? receiverUser.getId() : null;
            String receiverPhone = receiverUser != null ? receiverUser.getPhoneNumber() : null;
            String receiverName = receiverUser != null ? receiverUser.getFullName() : null;
            Instant occurredAt = tx.getCreatedAt() != null ? tx.getCreatedAt() : Instant.now();

            eventPublisher.publishEvent(TransactionCompletedEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .transactionId(tx.getId())
                    .transactionType(TransactionType.TOPUP)
                    .senderUserId(1L)
                    .senderPhone("0000000000")
                    .senderName("SYSTEM_USER")
                    .receiverUserId(receiverUserId)
                    .receiverPhone(receiverPhone)
                    .receiverName(receiverName)
                    .amount(tx.getAmount())
                    .description(tx.getDescription())
                    .occurredAt(occurredAt)
                    .build());

            log.info("Transaction {} successfully completed and credited to wallet {}", txId, userWalletId);
            return VnpayIpnResponse.success();
        } else {
            tx.setStatus(TransactionStatus.FAILED);
            tx.setExternalRef(transactionNo);
            transactionRepository.save(tx);

            log.warn("Transaction {} marked FAILED with gateway responseCode: {}", txId, responseCode);
            return VnpayIpnResponse.success();
        }
    }

    /**
     * Xử lý trang điều hướng Return URL sau khi người dùng thanh toán xong trên cổng VNPay (chỉ hiển thị kết quả, không cộng tiền).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> processReturn(Map<String, String> params) {
        Map<String, Object> result = new HashMap<>();
        boolean validSignature = vnpayService.verifySignature(params);
        result.put("validSignature", validSignature);

        if (!validSignature) {
            result.put("success", false);
            result.put("message", "Chữ ký không hợp lệ");
            return result;
        }

        String txnRef = params.get("vnp_TxnRef");
        String responseCode = params.get("vnp_ResponseCode");
        boolean isSuccess = "00".equals(responseCode);

        result.put("transactionId", txnRef);
        result.put("responseCode", responseCode);
        result.put("success", isSuccess);
        result.put("message", isSuccess ? "Thanh toán thành công" : "Thanh toán không thành công");
        return result;
    }

    /**
     * Tra cứu trạng thái giao dịch có bảo vệ chống IDOR (chỉ người gửi hoặc người nhận được phép xem).
     */
    @Transactional(readOnly = true)
    public TransactionResponse getTransactionStatus(Long userId, Long transactionId) {
        Transaction tx = transactionRepository.findById(transactionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy giao dịch: " + transactionId));

        if (userId != null) {
            Long senderUserId = tx.getSenderWallet() != null ? tx.getSenderWallet().getUserId() : null;
            Long receiverUserId = tx.getReceiverWallet() != null ? tx.getReceiverWallet().getUserId() : null;
            if (!userId.equals(senderUserId) && !userId.equals(receiverUserId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền truy cập thông tin giao dịch này");
            }
        }

        return TransactionResponse.builder()
                .id(tx.getId())
                .transactionId(tx.getId())
                .senderWalletId(tx.getSenderWalletId())
                .receiverWalletId(tx.getReceiverWalletId())
                .amount(tx.getAmount())
                .type(tx.getType())
                .status(tx.getStatus())
                .description(tx.getDescription())
                .externalRef(tx.getExternalRef())
                .createdAt(tx.getCreatedAt())
                .build();
    }

    /**
     * Retrieves transaction status by transaction ID without user restriction.
     */
    @Transactional(readOnly = true)
    public TransactionResponse getTransactionStatus(Long transactionId) {
        return getTransactionStatus(null, transactionId);
    }

    /**
     * Retrieves user wallet information and current balance.
     */
    @Transactional(readOnly = true)
    public WalletResponse getWalletBalance(Long userId) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy ví của người dùng: " + userId));

        return WalletResponse.builder()
                .id(wallet.getId())
                .walletId(wallet.getId())
                .userId(wallet.getUserId())
                .balance(wallet.getBalance())
                .currency(wallet.getCurrency())
                .status(wallet.getStatus())
                .updatedAt(wallet.getUpdatedAt())
                .build();
    }

    /**
     * Chuyển các lệnh nạp VNPay còn ở trạng thái PENDING quá thời hạn cấu hình sang FAILED,
     * tránh lệnh bỏ dở tồn đọng vĩnh viễn hoặc bị callback muộn cộng tiền sai thời điểm.
     */
    @Transactional
    public int expireStalePendingTopups() {
        Instant cutoff = Instant.now().minus(Duration.ofMinutes(Math.max(1L, pendingTopupTtlMinutes)));
        int expiredCount = transactionRepository.expireStalePendingTransactions(
                TransactionType.TOPUP,
                TransactionStatus.PENDING,
                TransactionStatus.FAILED,
                cutoff
        );
        if (expiredCount > 0) {
            log.info("Expired {} stale PENDING TOPUP transaction(s) created before {}", expiredCount, cutoff);
        }
        return expiredCount;
    }
}
