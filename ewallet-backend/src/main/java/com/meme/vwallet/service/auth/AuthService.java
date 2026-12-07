package com.meme.vwallet.service.auth;

import com.meme.vwallet.dto.request.LoginRequest;
import com.meme.vwallet.dto.request.RefreshTokenRequest;
import com.meme.vwallet.dto.request.RegisterRequest;
import com.meme.vwallet.dto.response.AuthResponse;
import com.meme.vwallet.entity.User;
import com.meme.vwallet.entity.Wallet;
import com.meme.vwallet.entity.enums.WalletStatus;
import com.meme.vwallet.exception.ConflictException;
import com.meme.vwallet.exception.InvalidTokenTypeException;
import com.meme.vwallet.exception.RateLimitExceededException;
import com.meme.vwallet.exception.TokenReuseException;
import com.meme.vwallet.exception.UserAlreadyExistsException;
import com.meme.vwallet.exception.UserLockedException;
import com.meme.vwallet.exception.UserNotFoundException;
import com.meme.vwallet.repository.UserRepository;
import com.meme.vwallet.repository.WalletRepository;
import com.meme.vwallet.security.JwtTokenProvider;
import com.meme.vwallet.security.UserPrincipal;
import com.meme.vwallet.util.PhoneNumberUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Slf4j
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final long refreshGracePeriodSeconds;

    @Value("${vwallet.auth.max-login-attempts:5}")
    private int maxLoginAttempts = 5;

    @Value("${vwallet.auth.lock-duration-minutes:15}")
    private long lockDurationMinutes = 15;

    public AuthService(
            UserRepository userRepository,
            WalletRepository walletRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            RedisTemplate<String, Object> redisTemplate,
            ObjectMapper objectMapper,
            @Value("${vwallet.jwt.refresh-grace-period-seconds:30}") long refreshGracePeriodSeconds
    ) {
        this.userRepository = userRepository;
        this.walletRepository = walletRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.refreshGracePeriodSeconds = refreshGracePeriodSeconds;
    }

    /**
     * Đăng ký người dùng mới kèm ví mặc định số dư 0 VND trong cùng một transaction DB,
     * sau đó khởi tạo cặp JWT token đầu tiên và lưu phiên đăng nhập vào Redis.
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedPhone = PhoneNumberUtils.normalize(request.getPhoneNumber());

        if (userRepository.existsByPhoneNumber(normalizedPhone)) {
            throw new UserAlreadyExistsException("Số điện thoại đã được đăng ký");
        }

        User user = User.builder()
                .phoneNumber(normalizedPhone)
                .fullName(request.getFullName())
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .status("ACTIVE")
                .build();
        user = userRepository.save(user);

        Wallet wallet = Wallet.builder()
                .user(user)
                .balance(0L)
                .currency("VND")
                .version(0L)
                .status(WalletStatus.ACTIVE)
                .build();
        walletRepository.save(wallet);

        String tokenId = UUID.randomUUID().toString();
        String accessToken = jwtTokenProvider.generateAccessToken(user.getId(), user.getPhoneNumber(), user.getFullName());
        String refreshToken = jwtTokenProvider.generateRefreshToken(user.getId(), tokenId);

        // Xóa cờ thu hồi/cache phiên cũ để phiên đăng ký mới sạch sẽ
        redisTemplate.delete("auth:logout_revoked:" + user.getId());
        revokeGracePeriodCache(user.getId());
        redisTemplate.opsForValue().set(
                "auth:refresh:" + user.getId(),
                tokenId,
                Duration.ofSeconds(jwtTokenProvider.getRefreshTokenExpirationSeconds())
        );

        return AuthResponse.builder()
                .userId(user.getId())
                .phoneNumber(user.getPhoneNumber())
                .fullName(user.getFullName())
                .hasPin(user.hasPin())
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenExpirationSeconds())
                .build();
    }

    /**
     * Xác thực người dùng theo số điện thoại và mật khẩu.
     * Chống brute-force (tối đa 5 lần sai -> khóa 15 phút) và ghi đè phiên đăng nhập cũ (Single-Device).
     */
    public AuthResponse login(LoginRequest request) {
        String normalizedPhone = PhoneNumberUtils.normalize(request.getPhoneNumber());

        String loginLockKey = "auth:login_lock:" + normalizedPhone;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(loginLockKey))) {
            throw new RateLimitExceededException(
                    "Đăng nhập sai quá nhiều lần. Vui lòng thử lại sau " + lockDurationMinutes + " phút."
            );
        }

        User user = userRepository.findByPhoneNumber(normalizedPhone).orElse(null);
        if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            handleFailedLoginAttempt(normalizedPhone);
            throw new BadCredentialsException("Số điện thoại hoặc mật khẩu không chính xác");
        }

        if (!"ACTIVE".equals(user.getStatus())) {
            throw new UserLockedException("Tài khoản của bạn đã bị khóa");
        }

        redisTemplate.delete("auth:login_fail:" + normalizedPhone);
        redisTemplate.delete(loginLockKey);
        // Xóa cờ thu hồi/cache phiên cũ để phiên đăng ký mới sạch sẽ
        redisTemplate.delete("auth:logout_revoked:" + user.getId());
        revokeGracePeriodCache(user.getId());

        String tokenId = UUID.randomUUID().toString();
        String accessToken = jwtTokenProvider.generateAccessToken(user.getId(), user.getPhoneNumber(), user.getFullName());
        String refreshToken = jwtTokenProvider.generateRefreshToken(user.getId(), tokenId);

        redisTemplate.opsForValue().set(
                "auth:refresh:" + user.getId(),
                tokenId,
                Duration.ofSeconds(jwtTokenProvider.getRefreshTokenExpirationSeconds())
        );

        return AuthResponse.builder()
                .userId(user.getId())
                .phoneNumber(user.getPhoneNumber())
                .fullName(user.getFullName())
                .hasPin(user.hasPin())
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenExpirationSeconds())
                .build();
    }

    /**
     * Cấp mới cặp JWT theo cơ chế xoay vòng Single-Device Refresh Token Rotation (RTR).
     * Sử dụng khóa phân tán Redis để tránh race condition khi client gửi nhiều request refresh đồng thời
     * và hỗ trợ khoảng đệm grace period 30s cho các request tới sát nhau.
     */
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        String refreshToken = request.getRefreshToken();
        if (refreshToken == null || !jwtTokenProvider.validateToken(refreshToken)) {
            throw new InvalidTokenTypeException("Refresh token không hợp lệ hoặc đã hết hạn");
        }

        String tokenType = jwtTokenProvider.getTokenType(refreshToken);
        if (!JwtTokenProvider.TOKEN_TYPE_REFRESH.equals(tokenType)) {
            throw new InvalidTokenTypeException("Loại token không hợp lệ, yêu cầu Refresh Token");
        }

        Long userId = jwtTokenProvider.getUserIdFromToken(refreshToken);
        String tokenId = jwtTokenProvider.getJtiFromToken(refreshToken);

        // Kiểm tra nhanh cache grace period (bỏ qua nếu user đã chủ động logout trước đó)
        String rotatedKey = "auth:rotated:" + tokenId;
        AuthResponse fastCached = readRotatedResponseIfSessionActive(userId, rotatedKey);
        if (fastCached != null) {
            return fastCached;
        }

        String lockKey = "auth:refresh_lock:" + userId;
        String lockToken = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, Duration.ofSeconds(5));
        boolean lockAcquired = Boolean.TRUE.equals(acquired);

        if (!lockAcquired) {
            // Nếu một request khác đang xoay vòng token cho user này, thử đọc lại cache grace period tối đa 3 lần (mỗi lần 100ms)
            for (int i = 0; i < 3; i++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ConflictException("Yêu cầu đang được xử lý, vui lòng thử lại");
                }
                AuthResponse retryCached = readRotatedResponseIfSessionActive(userId, rotatedKey);
                if (retryCached != null) {
                    return retryCached;
                }
            }
            throw new ConflictException("Yêu cầu đang được xử lý, vui lòng thử lại");
        }

        try {
            // Kiểm tra lại cache grace period sau khi đã giữ được khóa Redis
            AuthResponse lockedCached = readRotatedResponseIfSessionActive(userId, rotatedKey);
            if (lockedCached != null) {
                return lockedCached;
            }

            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new UserNotFoundException("Không tìm thấy người dùng"));

            if (!"ACTIVE".equals(user.getStatus())) {
                throw new UserLockedException("Tài khoản của bạn đã bị khóa");
            }

            String activeRefreshKey = "auth:refresh:" + userId;
            Object activeTokenId = redisTemplate.opsForValue().get(activeRefreshKey);
            if (activeTokenId == null || !tokenId.equals(String.valueOf(activeTokenId))) {
                // Phát hiện Refresh Token cũ bị dùng lại trái phép (ngoài grace period): thu hồi ngay phiên hiện hành để bảo vệ tài khoản
                redisTemplate.delete(activeRefreshKey);
                throw new TokenReuseException("Phát hiện token đã qua sử dụng hoặc phiên đăng nhập không hợp lệ");
            }

            String newTokenId = UUID.randomUUID().toString();
            String newAccessToken = jwtTokenProvider.generateAccessToken(user.getId(), user.getPhoneNumber(), user.getFullName());
            String newRefreshToken = jwtTokenProvider.generateRefreshToken(user.getId(), newTokenId);

            AuthResponse authResponse = AuthResponse.builder()
                    .userId(user.getId())
                    .phoneNumber(user.getPhoneNumber())
                    .fullName(user.getFullName())
                    .hasPin(user.hasPin())
                    .accessToken(newAccessToken)
                    .refreshToken(newRefreshToken)
                    .tokenType("Bearer")
                    .expiresIn(jwtTokenProvider.getAccessTokenExpirationSeconds())
                    .build();

            // Cập nhật ID của Refresh Token đang hoạt động trên Redis
            redisTemplate.opsForValue().set(
                    activeRefreshKey,
                    newTokenId,
                    Duration.ofSeconds(jwtTokenProvider.getRefreshTokenExpirationSeconds())
            );

            // Lưu tạm phản hồi cho token vừa xoay vòng trong khoảng grace period và ghi nhận token gần nhất để dọn khi logout/login lại
            try {
                String serialized = objectMapper.writeValueAsString(authResponse);
                Duration graceTtl = Duration.ofSeconds(refreshGracePeriodSeconds);
                redisTemplate.opsForValue().set(rotatedKey, serialized, graceTtl);
                redisTemplate.opsForValue().set("auth:last_rotated:" + userId, tokenId, graceTtl);
            } catch (Exception e) {
                log.error("Failed to serialize rotated AuthResponse for token {}", tokenId, e);
            }

            return authResponse;
        } finally {
            Object currentLock = redisTemplate.opsForValue().get(lockKey);
            if (lockToken.equals(currentLock)) {
                redisTemplate.delete(lockKey);
            }
        }
    }

    /**
     * Đăng xuất tài khoản: đưa jti của Access Token vào blacklist Redis theo thời gian sống còn lại,
     * xóa Refresh Token hiện hành và vô hiệu hóa cache grace period của lần refresh gần nhất.
     */
    public void logout(UserPrincipal principal, String refreshToken) {
        Long userId = null;
        if (principal != null) {
            userId = principal.getUserId();
            String jti = principal.getJti();
            Instant expiresAt = principal.getExpiresAt();
            if (jti != null && expiresAt != null) {
                long remainingSeconds = Duration.between(Instant.now(), expiresAt).getSeconds();
                if (remainingSeconds > 0) {
                    redisTemplate.opsForValue().set("auth:blacklist:" + jti, "REVOKED", Duration.ofSeconds(remainingSeconds));
                }
            }
        }
        if (userId == null && refreshToken != null && jwtTokenProvider.validateToken(refreshToken)) {
            try {
                userId = jwtTokenProvider.getUserIdFromToken(refreshToken);
            } catch (Exception ignored) {
            }
        }
        if (userId != null) {
            redisTemplate.delete("auth:refresh:" + userId);
            revokeGracePeriodCache(userId);
            redisTemplate.opsForValue().set(
                    "auth:logout_revoked:" + userId,
                    "REVOKED",
                    Duration.ofSeconds(Math.max(1L, refreshGracePeriodSeconds))
            );
        }
    }

    private void handleFailedLoginAttempt(String normalizedPhone) {
        String failKey = "auth:login_fail:" + normalizedPhone;
        Long count = redisTemplate.opsForValue().increment(failKey);
        Duration lockDuration = Duration.ofMinutes(Math.max(1L, lockDurationMinutes));
        if (count != null && count == 1L) {
            redisTemplate.expire(failKey, lockDuration);
        }
        if (count != null && count >= maxLoginAttempts) {
            redisTemplate.opsForValue().set("auth:login_lock:" + normalizedPhone, "LOCKED", lockDuration);
            redisTemplate.delete(failKey);
            throw new RateLimitExceededException(
                    "Bạn đã nhập sai mật khẩu quá " + maxLoginAttempts + " lần. Vui lòng thử lại sau " + lockDurationMinutes + " phút."
            );
        }
    }

    private AuthResponse readRotatedResponseIfSessionActive(Long userId, String rotatedKey) {
        if (Boolean.TRUE.equals(redisTemplate.hasKey("auth:logout_revoked:" + userId))) {
            return null;
        }
        Object cachedRotated = redisTemplate.opsForValue().get(rotatedKey);
        return deserializeAuthResponse(cachedRotated);
    }

    private void revokeGracePeriodCache(Long userId) {
        String lastRotatedKey = "auth:last_rotated:" + userId;
        Object lastTokenId = redisTemplate.opsForValue().get(lastRotatedKey);
        if (lastTokenId != null) {
            redisTemplate.delete("auth:rotated:" + lastTokenId);
            redisTemplate.delete(lastRotatedKey);
        }
    }

    private AuthResponse deserializeAuthResponse(Object value) {
        if (value == null) {
            return null;
        }
        try {
            if (value instanceof AuthResponse authResponse) {
                return authResponse;
            }
            if (value instanceof String jsonStr) {
                return objectMapper.readValue(jsonStr, AuthResponse.class);
            }
            return objectMapper.convertValue(value, AuthResponse.class);
        } catch (Exception e) {
            log.error("Failed to deserialize cached AuthResponse", e);
            return null;
        }
    }
}
