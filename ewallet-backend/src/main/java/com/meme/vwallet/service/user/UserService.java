package com.meme.vwallet.service.user;

import com.meme.vwallet.entity.User;
import com.meme.vwallet.exception.InvalidPinException;
import com.meme.vwallet.exception.PinAlreadySetException;
import com.meme.vwallet.exception.PinNotSetException;
import com.meme.vwallet.exception.RateLimitExceededException;
import com.meme.vwallet.exception.UserNotFoundException;
import com.meme.vwallet.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

/**
 * Service quản lý người dùng và mã PIN giao dịch (mã hóa BCrypt, đổi PIN và khóa chống brute-force).
 */
@Service
@RequiredArgsConstructor
public class UserService {

    private static final String PIN_FAIL_KEY_PREFIX = "auth:pin_fail:";
    private static final String PIN_LOCK_KEY_PREFIX = "auth:pin_lock:";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RedisTemplate<String, Object> redisTemplate;

    @Value("${vwallet.auth.max-pin-attempts:5}")
    private int maxPinAttempts = 5;

    @Value("${vwallet.auth.lock-duration-minutes:15}")
    private long lockDurationMinutes = 15;

    /**
     * Kiểm tra mã PIN giao dịch kèm giới hạn sai tối đa 5 lần (vượt ngưỡng khóa 15 phút trong Redis).
     * Lưu ý: cần gọi bên ngoài transaction ghi DB để bộ đếm sai không bị rollback khi ném exception.
     */
    @Transactional(readOnly = true)
    public void verifyPin(Long userId, String rawPin) {
        String lockKey = PIN_LOCK_KEY_PREFIX + userId;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(lockKey))) {
            throw new RateLimitExceededException(
                    "Bạn đã nhập sai mã PIN quá nhiều lần. Vui lòng thử lại sau " + lockDurationMinutes + " phút."
            );
        }

        User user = findById(userId);
        if (!user.hasPin()) {
            throw new PinNotSetException("Tài khoản chưa cài đặt mã PIN giao dịch. Vui lòng thiết lập mã PIN trước khi thực hiện giao dịch.");
        }
        if (rawPin == null || !passwordEncoder.matches(rawPin, user.getPinHash())) {
            handleFailedPinAttempt(userId, lockKey);
            throw new InvalidPinException("Mã PIN không chính xác");
        }

        redisTemplate.delete(PIN_FAIL_KEY_PREFIX + userId);
    }

    private void handleFailedPinAttempt(Long userId, String lockKey) {
        String failKey = PIN_FAIL_KEY_PREFIX + userId;
        Long count = redisTemplate.opsForValue().increment(failKey);
        Duration lockDuration = Duration.ofMinutes(Math.max(1L, lockDurationMinutes));
        if (count != null && count == 1L) {
            redisTemplate.expire(failKey, lockDuration);
        }
        if (count != null && count >= maxPinAttempts) {
            redisTemplate.opsForValue().set(lockKey, "LOCKED", lockDuration);
            redisTemplate.delete(failKey);
            throw new RateLimitExceededException(
                    "Bạn đã nhập sai mã PIN quá " + maxPinAttempts + " lần. Vui lòng thử lại sau " + lockDurationMinutes + " phút."
            );
        }
    }

    @Transactional
    public void setPin(Long userId, String newPin) {
        User user = findById(userId);
        setPinInternal(user, newPin);
    }

    @Transactional
    public void setInitialPin(Long userId, String pin) {
        User user = findById(userId);
        if (user.hasPin()) {
            throw new PinAlreadySetException("Mã PIN giao dịch đã được thiết lập. Không thể cài đặt lại tại endpoint này.");
        }
        setPinInternal(user, pin);
    }

    @Transactional
    public void changePin(Long userId, String currentPin, String newPin) {
        verifyPin(userId, currentPin);
        if (currentPin.equals(newPin)) {
            throw new IllegalArgumentException("Mã PIN mới phải khác mã PIN hiện tại");
        }
        User user = findById(userId);
        setPinInternal(user, newPin);
    }

    private void setPinInternal(User user, String pin) {
        user.setPinHash(passwordEncoder.encode(pin));
        userRepository.save(user);
    }

    @Transactional(readOnly = true)
    public User findById(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("Không tìm thấy người dùng với id: " + userId));
    }

    @Transactional(readOnly = true)
    public User findByPhoneNumber(String phoneNumber) {
        return userRepository.findByPhoneNumber(phoneNumber)
                .orElseThrow(() -> new UserNotFoundException("Không tìm thấy người dùng với số điện thoại: " + phoneNumber));
    }
}
