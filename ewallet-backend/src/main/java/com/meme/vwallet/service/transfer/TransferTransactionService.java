package com.meme.vwallet.service.transfer;

import com.meme.vwallet.service.ledger.LedgerService;
import com.meme.vwallet.service.user.UserService;

import com.meme.vwallet.dto.request.TransferRequest;
import com.meme.vwallet.dto.response.TransferResponse;
import com.meme.vwallet.entity.Transaction;
import com.meme.vwallet.entity.User;
import com.meme.vwallet.entity.Wallet;
import com.meme.vwallet.entity.enums.TransactionStatus;
import com.meme.vwallet.entity.enums.TransactionType;
import com.meme.vwallet.entity.enums.WalletStatus;
import com.meme.vwallet.event.TransactionCompletedEvent;
import com.meme.vwallet.exception.IdempotencyConflictException;
import com.meme.vwallet.exception.InvalidPhoneFormatException;
import com.meme.vwallet.exception.UserLockedException;
import com.meme.vwallet.exception.WalletException;
import com.meme.vwallet.repository.TransactionRepository;
import com.meme.vwallet.repository.WalletRepository;
import com.meme.vwallet.util.PhoneNumberUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransferTransactionService {

    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;
    private final UserService userService;
    private final LedgerService ledgerService;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${vwallet.system.user-id:1}")
    private Long systemUserId = 1L;

    @Value("${vwallet.system.wallet-id:1}")
    private Long systemWalletId = 1L;

    @Transactional
    public TransferResponse executeTransferTx(Long senderUserId, String idempotencyKey, TransferRequest request) {
        // 1. Kiểm tra tài khoản người gửi và chỉ lấy ID ví thuần (không nạp Wallet vào L1 cache trước khi lock)
        User senderUser = userService.findById(senderUserId);
        if (systemUserId.equals(senderUser.getId())) {
            throw new WalletException("Không thể chuyển tiền từ tài khoản hệ thống");
        }
        if (!"ACTIVE".equals(senderUser.getStatus())) {
            throw new UserLockedException("Tài khoản người gửi đã bị khóa");
        }

        Long senderWalletId = walletRepository.findIdByUserId(senderUser.getId())
                .orElseThrow(() -> new WalletException("Không tìm thấy ví của người gửi"));
        if (systemWalletId.equals(senderWalletId)) {
            throw new WalletException("Không thể chuyển tiền từ tài khoản hệ thống");
        }

        // 2. Dự phòng idempotency ở tầng DB phòng trường hợp cache Redis hết hạn hoặc bị mất
        Optional<Transaction> existingTxOpt = transactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existingTxOpt.isPresent()) {
            Transaction existingTx = existingTxOpt.get();
            if (existingTx.getSenderWallet() == null
                    || !existingTx.getSenderWallet().getId().equals(senderWalletId)
                    || existingTx.getType() != TransactionType.P2P_TRANSFER) {
                throw new IdempotencyConflictException("Idempotency key đã được sử dụng");
            }
            log.info("Returning existing DB transaction for idempotencyKey: {}", idempotencyKey);
            return mapToResponse(existingTx, existingTx.getCreatedAt());
        }

        // 3. Chuẩn hóa SĐT, kiểm tra tài khoản người nhận và lấy ID ví thuần
        String normalizedReceiverPhone;
        try {
            normalizedReceiverPhone = PhoneNumberUtils.normalize(request.getReceiverPhone());
        } catch (IllegalArgumentException ex) {
            throw new InvalidPhoneFormatException("Số điện thoại người nhận không đúng định dạng Việt Nam");
        }

        User receiverUser = userService.findByPhoneNumber(normalizedReceiverPhone);
        if (systemUserId.equals(receiverUser.getId())) {
            throw new WalletException("Không thể chuyển tiền tới tài khoản hệ thống");
        }
        if (!"ACTIVE".equals(receiverUser.getStatus())) {
            throw new WalletException("Tài khoản người nhận không ở trạng thái hoạt động");
        }

        Long receiverWalletId = walletRepository.findIdByUserId(receiverUser.getId())
                .orElseThrow(() -> new WalletException("Không tìm thấy ví của người nhận"));
        if (systemWalletId.equals(receiverWalletId)) {
            throw new WalletException("Không thể chuyển tiền tới tài khoản hệ thống");
        }

        // 4. Chặn tự chuyển tiền cho chính mình trước khi khóa dòng DB
        if (senderWalletId.equals(receiverWalletId)) {
            throw new WalletException("Không thể tự chuyển tiền cho chính mình");
        }

        // 5. Khóa bi quan (FOR UPDATE) hai ví theo thứ tự ID tăng dần (min -> max) để triệt tiêu nguy cơ deadlock
        // khi A chuyển B đồng thời B chuyển ngược lại cho A
        Long firstId = Math.min(senderWalletId, receiverWalletId);
        Long secondId = Math.max(senderWalletId, receiverWalletId);

        Wallet firstLocked = walletRepository.findByIdForUpdate(firstId)
                .orElseThrow(() -> new WalletException("Không tìm thấy ví: " + firstId));
        Wallet secondLocked = walletRepository.findByIdForUpdate(secondId)
                .orElseThrow(() -> new WalletException("Không tìm thấy ví: " + secondId));

        Wallet lockedSender = senderWalletId.equals(firstId) ? firstLocked : secondLocked;
        Wallet lockedReceiver = receiverWalletId.equals(firstId) ? firstLocked : secondLocked;

        // 6. Kiểm tra lại trạng thái ví SAU khi đã giữ khóa dòng (tránh lỗi TOCTOU nếu ví vừa bị khóa ngay trước đó)
        if (lockedSender.getStatus() != WalletStatus.ACTIVE) {
            throw new WalletException("Ví người gửi không ở trạng thái hoạt động: " + lockedSender.getStatus());
        }
        if (lockedReceiver.getStatus() != WalletStatus.ACTIVE) {
            throw new WalletException("Ví người nhận không ở trạng thái hoạt động: " + lockedReceiver.getStatus());
        }

        // 7. Lưu bản ghi giao dịch chính
        Transaction tx = Transaction.builder()
                .idempotencyKey(idempotencyKey)
                .senderWallet(lockedSender)
                .receiverWallet(lockedReceiver)
                .amount(request.getAmount())
                .type(TransactionType.P2P_TRANSFER)
                .status(TransactionStatus.COMPLETED)
                .description(request.getDescription())
                .build();
        tx = transactionRepository.save(tx);

        // 8. Ghi sổ cái kép DEBIT/CREDIT và cập nhật số dư hai ví
        ledgerService.executeDoubleEntry(tx, lockedSender, lockedReceiver, request.getAmount());

        // 9. Đồng bộ timestamp và phát sự kiện (sẽ được đẩy lên Kafka sau khi DB commit thành công)
        Instant occurredAt = tx.getCreatedAt() != null ? tx.getCreatedAt() : Instant.now();

        eventPublisher.publishEvent(TransactionCompletedEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .transactionId(tx.getId())
                .transactionType(TransactionType.P2P_TRANSFER)
                .senderUserId(senderUser.getId())
                .senderPhone(senderUser.getPhoneNumber())
                .senderName(senderUser.getFullName())
                .receiverUserId(receiverUser.getId())
                .receiverPhone(receiverUser.getPhoneNumber())
                .receiverName(receiverUser.getFullName())
                .amount(request.getAmount())
                .description(tx.getDescription())
                .occurredAt(occurredAt)
                .build());

        return mapToResponse(tx, occurredAt);
    }

    private TransferResponse mapToResponse(Transaction tx, Instant createdAt) {
        return TransferResponse.builder()
                .success(true)
                .transactionId(tx.getId())
                .senderWalletId(tx.getSenderWallet().getId())
                .receiverWalletId(tx.getReceiverWallet().getId())
                .amount(tx.getAmount())
                .status(tx.getStatus())
                .createdAt(createdAt)
                .build();
    }
}
