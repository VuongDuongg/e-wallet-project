package com.meme.vwallet.service.idempotency;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;

/**
 * Service chống trùng lặp giao dịch phân tán dùng Redis:
 * giữ khóa tạm (SETNX 120s) khi giao dịch đang chạy và lưu biên lai JSON 24h sau khi thành công.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private static final String PROCESSING_STATUS = "PROCESSING";
    private static final Duration DEFAULT_LOCK_TTL = Duration.ofSeconds(120);

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;

    /**
     * Khóa giao dịch theo namespace user cho luồng chuyển tiền P2P để hai user khác nhau không đụng key.
     */
    public String formatTransferKey(Long senderUserId, String idempotencyKey) {
        return "idemp:transfer:" + senderUserId + ":" + idempotencyKey;
    }

    /**
     * Khóa giao dịch theo namespace user cho luồng rút tiền.
     */
    public String formatWithdrawKey(Long userId, String idempotencyKey) {
        return "idemp:withdraw:" + userId + ":" + idempotencyKey;
    }

    /**
     * Giữ khóa phân tán bằng Redis SETNX với TTL 120s.
     * Trả về false nếu cùng khóa đang được xử lý hoặc đã tồn tại biên lai.
     */
    public boolean acquireLock(String key) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, PROCESSING_STATUS, DEFAULT_LOCK_TTL);
        return Boolean.TRUE.equals(acquired);
    }

    /**
     * Giải phóng ngay khóa idempotency trên Redis (chỉ gọi khi giao dịch gặp lỗi trước lúc commit).
     */
    public void releaseLock(String key) {
        redisTemplate.delete(key);
    }

    /**
     * Lưu kết quả biên lai dạng JSON vào Redis với TTL (thường 24h) để các lần retry sau trả về ngay 200 OK.
     */
    public void saveReceipt(String key, Object receiptPayload, Duration ttl) {
        try {
            String json = objectMapper.writeValueAsString(receiptPayload);
            redisTemplate.opsForValue().set(key, json, ttl);
        } catch (Exception e) {
            log.error("Failed to serialize receipt payload for key {}", key, e);
            throw new RuntimeException("Không thể tuần tự hóa biên lai giao dịch", e);
        }
    }

    /**
     * Đọc và giải mã biên lai đã cache trong Redis.
     * Trả về rỗng nếu key chưa có hoặc trạng thái đang là "PROCESSING".
     */
    public <T> Optional<T> getReceipt(String key, Class<T> clazz) {
        Object value = redisTemplate.opsForValue().get(key);
        if (value == null || PROCESSING_STATUS.equals(value)) {
            return Optional.empty();
        }

        try {
            if (value instanceof String jsonStr) {
                return Optional.ofNullable(objectMapper.readValue(jsonStr, clazz));
            } else if (clazz.isInstance(value)) {
                return Optional.of(clazz.cast(value));
            } else {
                return Optional.ofNullable(objectMapper.convertValue(value, clazz));
            }
        } catch (Exception e) {
            log.error("Failed to deserialize receipt payload for key {}", key, e);
            throw new RuntimeException("Không thể giải mã biên lai giao dịch", e);
        }
    }
}
