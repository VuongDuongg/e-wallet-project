package com.meme.vwallet.service.transfer;

import com.meme.vwallet.service.idempotency.IdempotencyService;
import com.meme.vwallet.service.user.UserService;

import com.meme.vwallet.dto.request.TransferRequest;
import com.meme.vwallet.dto.response.TransferResponse;
import com.meme.vwallet.exception.IdempotencyConflictException;
import com.meme.vwallet.exception.InvalidPhoneFormatException;
import com.meme.vwallet.util.PhoneNumberUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransferService {

    private static final Duration RECEIPT_TTL = Duration.ofHours(24);
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;

    private final UserService userService;
    private final IdempotencyService idempotencyService;
    private final TransferTransactionService transferTransactionService;

    /**
     * Hàm điều phối vòng ngoài (KHÔNG mở @Transactional DB):
     * 1. Validate đầu vào và kiểm tra biên lai cache / giữ khóa Redis idempotency.
     * 2. Xác thực mã PIN bằng BCrypt bên ngoài DB transaction để không chiếm connection pool lâu.
     * 3. Ủy quyền ghi DB sang {@link TransferTransactionService}, rồi mới lưu biên lai vào Redis.
     */
    public TransferResponse transfer(Long senderUserId, String idempotencyKey, TransferRequest request) {
        validateTransferInputs(senderUserId, idempotencyKey, request);

        String redisKey = idempotencyService.formatTransferKey(senderUserId, idempotencyKey);

        // 1. Trả về ngay kết quả cũ nếu giao dịch này đã từng hoàn tất trước đó
        Optional<TransferResponse> cachedReceipt = idempotencyService.getReceipt(redisKey, TransferResponse.class);
        if (cachedReceipt.isPresent()) {
            log.info("Returning cached transfer response for key: {}", redisKey);
            return cachedReceipt.get();
        }

        // 2. Giữ khóa phân tán trong Redis (chống hai request giống nhau bấm đúp cùng lúc)
        boolean locked = idempotencyService.acquireLock(redisKey);
        if (!locked) {
            log.warn("Idempotency conflict for key: {}", redisKey);
            throw new IdempotencyConflictException("Giao dịch đang được xử lý, vui lòng không gửi lại yêu cầu");
        }

        // 3. Kiểm tra PIN ngoài transaction DB, sau đó thực thi trừ/cộng tiền trong transaction DB
        TransferResponse response;
        try {
            userService.verifyPin(senderUserId, request.getPin());
            response = transferTransactionService.executeTransferTx(senderUserId, idempotencyKey, request);
            if (response == null) {
                throw new IllegalStateException("Giao dịch chuyển tiền không trả về kết quả");
            }
        } catch (Exception e) {
            log.error("Transfer failed for sender: {}, error: {}", senderUserId, e.getMessage());
            safeReleaseLock(redisKey);
            throw e;
        }

        // 4. Lưu biên lai sau khi DB đã commit: nếu Redis lỗi lúc này tuyệt đối không rollback hay xóa nhầm lock
        try {
            idempotencyService.saveReceipt(redisKey, response, RECEIPT_TTL);
        } catch (Exception ex) {
            log.warn("Failed to cache transfer receipt in Redis after commit for key={}, senderUserId={}: {}",
                    redisKey, senderUserId, ex.getMessage());
        }

        return response;
    }

    private void validateTransferInputs(Long senderUserId, String idempotencyKey, TransferRequest request) {
        if (senderUserId == null) {
            throw new IllegalArgumentException("Thông tin người gửi không hợp lệ");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key không được để trống");
        }
        if (idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException("Idempotency-Key không được vượt quá " + MAX_IDEMPOTENCY_KEY_LENGTH + " ký tự");
        }
        if (request == null) {
            throw new IllegalArgumentException("Yêu cầu chuyển tiền không hợp lệ");
        }
        if (request.getAmount() == null || request.getAmount() <= 0) {
            throw new IllegalArgumentException("Số tiền chuyển phải lớn hơn 0");
        }
        if (request.getReceiverPhone() == null || request.getReceiverPhone().isBlank()) {
            throw new IllegalArgumentException("Số điện thoại người nhận không được để trống");
        }
        try {
            PhoneNumberUtils.normalize(request.getReceiverPhone());
        } catch (IllegalArgumentException ex) {
            throw new InvalidPhoneFormatException("Số điện thoại người nhận không đúng định dạng Việt Nam");
        }
    }

    private void safeReleaseLock(String redisKey) {
        try {
            idempotencyService.releaseLock(redisKey);
        } catch (Exception ex) {
            log.warn("Failed to release idempotency lock for key {}: {}", redisKey, ex.getMessage());
        }
    }
}
