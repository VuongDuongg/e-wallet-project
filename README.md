# 💳 VWallet — E-Wallet Backend Engine

[![Java](https://img.shields.io/badge/Java-25-orange.svg?style=flat&logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.2-brightgreen.svg?style=flat&logo=springboot)](https://spring.io/projects/spring-boot)
[![MySQL](https://img.shields.io/badge/MySQL-8.0%20InnoDB-blue.svg?style=flat&logo=mysql)](https://www.mysql.com/)
[![Redis](https://img.shields.io/badge/Redis-7%20Alpine-red.svg?style=flat&logo=redis)](https://redis.io/)
[![Kafka](https://img.shields.io/badge/Apache%20Kafka-3.9-black.svg?style=flat&logo=apachekafka)](https://kafka.apache.org/)
[![Flyway](https://img.shields.io/badge/Flyway-12.4-CC0200.svg?style=flat)](https://flywaydb.org/)
[![CI](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF.svg?style=flat&logo=githubactions)](.github/workflows/ci.yml)

Hệ thống backend lõi Ví điện tử (**VWallet Core Backend Engine**) xây dựng trên Spring Boot 4 / Java 25 với trọng tâm là tính toàn vẹn tài chính (**Double-Entry Ledger**), an toàn đồng thời (**Deadlock-Free Pessimistic Locking + Redis Idempotency**), bảo mật phiên JWT/PIN, và luồng thông báo bất đồng bộ (**Kafka + SSE**).

---

## 📑 Mục lục
- [1. Tính năng & Kiến trúc nổi bật](#1-tính-năng--kiến-trúc-nổi-bật)
- [2. Cấu trúc thư mục](#2-cấu-trúc-thư-mục)
- [3. Danh sách API chính](#3-danh-sách-api-chính)
- [4. Khởi chạy nhanh bằng Docker Compose](#4-khởi-chạy-nhanh-bằng-docker-compose)
- [5. Chạy Local phục vụ phát triển (IDE)](#5-chạy-local-phục-vụ-phát-triển-ide)
- [6. Cấu hình Production (`prod` profile)](#6-cấu-hình-production-prod-profile)
- [7. Dữ liệu khởi tạo & Tài khoản thử nghiệm](#7-dữ-liệu-khởi-tạo--tài-khoản-thử-nghiệm)
- [8. Kiểm thử & CI/CD](#8-kiểm-thử--cicd)
- [9. Lộ trình phát triển (Roadmap)](#9-lộ-trình-phát-triển-roadmap)

---

## 1. Tính năng & Kiến trúc nổi bật

- **Sổ cái kế toán kép (Double-Entry Ledger):** Mọi giao dịch (`TOPUP`, `P2P_TRANSFER`, `WITHDRAW`) sinh cặp bút toán đối ứng `DEBIT`/`CREDIT` bất biến trong `ledger_entries` kết hợp ràng buộc DB `CHECK (balance >= 0)`.
- **Chuyển tiền P2P chống Deadlock:** Khóa bi quan (`PESSIMISTIC_WRITE`) các ví theo thứ tự ID tăng dần `min(id), max(id)`, chặn tự chuyển và kiểm tra PIN giao dịch bằng BCrypt.
- **Idempotency phân tán + DB Fallback:** Header `Idempotency-Key` được khóa bằng Redis `SETNX` (TTL 120s), lưu biên lai 24h ngoài DB `@Transactional`, kèm kiểm tra dự phòng theo `idempotency_key` trong MySQL.
- **Tích hợp VNPay 2-Phase & Tự động dọn lệnh hết hạn:**
  - Khởi tạo thanh toán ký HMAC-SHA512 và xử lý IPN Webhook (`GET` & `POST`) với so sánh chữ ký constant-time (`MessageDigest.isEqual`), kiểm tra trạng thái `TOPUP`/`PENDING`, chống tràn số `Math.multiplyExact`.
  - `PendingTopupExpirationScheduler` tự động chuyển các giao dịch `TOPUP` `PENDING` quá hạn (mặc định 30 phút) sang `FAILED` bằng câu lệnh cập nhật nguyên tử.
- **Rút tiền & Mã QR chuyển tiền:**
  - Rút tiền về tài khoản ngân hàng (`POST /api/v1/withdrawals`) có PIN verification và idempotency.
  - Tạo & giải mã QR tĩnh/động ký HMAC-SHA256 (`QrCodeService`) kèm kiểm tra hạn dùng và tra cứu người nhận có rate-limit (`30 req/phút`).
- **Xác thực JWT & Chống Brute-Force:**
  - Single-device Refresh Token Rotation + 30s grace period, thu hồi sạch khi `logout`/`login`/`register`, fail-closed trả `503 SERVICE_UNAVAILABLE` nếu Redis blacklist gián đoạn.
  - Khóa tạm 15 phút sau 5 lần đăng nhập hoặc nhập sai PIN liên tiếp.
- **Thông báo thời gian thực (Kafka + SSE):**
  - `@TransactionalEventListener(phase = AFTER_COMMIT)` + `@Async` phát `TransactionCompletedEvent` lên Kafka; `NotificationConsumer` lưu inbox idempotent và đẩy qua SSE (`/api/v1/notifications/stream`).
- **Sẵn sàng vận hành (Production-Ready vừa đủ):**
  - **Flyway Migrations:** Tách schema `V1__init_schema.sql`, hệ thống ví tổng `V2__seed_system_wallet.sql`, và tài khoản demo dev `db/seed/V3__seed_demo_accounts.sql` (tự động loại bỏ ở profile `prod`).
  - **Observability & Security:** Spring Boot Actuator chỉ mở công khai `/actuator/health/**` và `/actuator/info`, gắn header & SLF4J MDC `X-Request-Id` trên mọi request.
  - **Fail-fast Guard (`prod`):** `ProductionSecurityValidator` chặn khởi động nếu thiếu secret, secret `< 32` bytes, dùng dev default, hoặc cấu hình CORS `*`.

---

## 2. Cấu trúc thư mục

```text
e-wallet-project/
├── .github/workflows/ci.yml           # CI: Validate Compose, mvnw verify (Testcontainers), Docker build
├── docker/
│   ├── docker-compose.yml             # MySQL 8, Redis 7, Kafka 3.9 (healthchecks) + Backend container
│   └── .env.example                   # Mẫu biến môi trường cho Docker / Production
├── docs/superpowers/                  # Đặc tả kiến trúc & kế hoạch các pha phát triển
├── ewallet-backend/
│   ├── Dockerfile                     # Multi-stage build Java 25, non-root user, HEALTHCHECK
│   ├── pom.xml                        # Spring Boot 4.1.2, Flyway 12.4, Actuator, Testcontainers 2.0
│   └── src/
│       ├── main/java/com/meme/vwallet/
│       │   ├── config/                # SecurityBeansConfig, RequestCorrelationFilter, ProductionSecurityValidator, SchedulingConfig, OpenApiConfig, RedisConfig, AsyncConfig
│       │   ├── controller/            # Auth, User, Wallet, Transfer, Payment, Withdrawal, Qr, Notification
│       │   ├── dto/                   # Request & Response DTOs kèm Bean Validation
│       │   ├── entity/                # User, Wallet, Transaction, LedgerEntry, Withdrawal, Notification
│       │   ├── event/                 # TransactionCompletedEvent & AFTER_COMMIT Kafka Publisher
│       │   ├── exception/             # Custom Exceptions & GlobalExceptionHandler chuẩn JSON
│       │   ├── kafka/                 # NotificationConsumer idempotent + SSE push
│       │   ├── repository/            # Spring Data JPA Repositories + Pessimistic Lock
│       │   ├── security/              # JwtTokenProvider, JwtAuthenticationFilter, @CurrentUser
│       │   └── service/               # auth, idempotency, ledger, notification, payment, qr, transaction, transfer, user, withdrawal
│       ├── main/resources/
│       │   ├── application.yaml       # Cấu hình mặc định (env-overridable cho dev)
│       │   ├── application-prod.yaml  # Cấu hình siết bảo mật cho môi trường production
│       │   └── db/
│       │       ├── migration/         # V1__init_schema.sql, V2__seed_system_wallet.sql
│       │       └── seed/              # V3__seed_demo_accounts.sql (dev/test only)
│       └── test/                      # Unit tests, WebMvc tests, Integration & Testcontainers (*IT)
└── ewallet-mobile/                    # Placeholder cho ứng dụng Flutter Mobile (Phase D)
```

---

## 3. Danh sách API chính

> Xem tài liệu tương tác chi tiết tại `http://localhost:8080/swagger-ui.html` (OpenAPI spec `/v3/api-docs`).

| Nhóm | Endpoint | Mô tả |
|---|---|---|
| **Auth** | `POST /api/v1/auth/register`, `/login`, `/refresh`, `/logout` | Đăng ký (kèm tạo ví), đăng nhập JWT, xoay vòng token, đăng xuất thu hồi phiên |
| **User & PIN** | `GET /api/v1/users/me`, `GET /api/v1/users/lookup?phone=...` | Thông tin tài khoản & tra cứu người nhận (có rate limit) |
| **PIN** | `POST /api/v1/users/pin`, `PUT /api/v1/users/pin` | Cài đặt PIN lần đầu & đổi PIN (có brute-force lockout) |
| **Wallet** | `GET /api/v1/wallets/me` | Tra cứu số dư ví và trạng thái |
| **P2P Transfer** | `POST /api/v1/transfers` | Chuyển tiền P2P kèm `Idempotency-Key` & `pin` |
| **Top-up VNPay** | `POST /api/v1/payments/topup`, `GET/POST /api/v1/payments/webhook`, `GET /api/v1/payments/vnpay-return` | Tạo URL thanh toán VNPay & xử lý IPN Webhook |
| **Withdrawal** | `POST /api/v1/withdrawals` | Rút tiền về ngân hàng kèm `Idempotency-Key` & `pin` |
| **Transactions** | `GET /api/v1/transactions`, `GET /api/v1/transactions/{id}` | Lịch sử giao dịch phân trang/lọc & chi tiết giao dịch (chống IDOR) |
| **QR Code** | `POST /api/v1/qr/generate`, `POST /api/v1/qr/parse` | Tạo & xác thực chữ ký QR chuyển tiền STATIC / DYNAMIC |
| **Notifications** | `GET /api/v1/notifications`, `/unread-count`, `PATCH /{id}/read`, `/read-all`, `GET /stream` | Hộp thư thông báo & luồng SSE real-time |
| **Ops** | `GET /actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`, `/actuator/info` | Health probes & thông tin dịch vụ |

---

## 4. Khởi chạy nhanh bằng Docker Compose

Chạy toàn bộ hệ thống (MySQL 8, Redis 7, Apache Kafka 3.9, VWallet Backend) bằng một lệnh từ thư mục gốc dự án:

```bash
docker compose -f docker/docker-compose.yml up -d --build
```

Kiểm tra trạng thái dịch vụ:

```bash
docker compose -f docker/docker-compose.yml ps
curl http://localhost:8080/actuator/health
```

Nếu chỉ muốn khởi động hạ tầng để debug backend từ IDE:

```bash
docker compose -f docker/docker-compose.yml up -d mysql redis kafka
```

---

## 5. Chạy Local phục vụ phát triển (IDE)

**Yêu cầu:** JDK 25+, Maven 3.9+ (hoặc `./mvnw` / `mvnw.cmd`), Docker Compose cho MySQL/Redis/Kafka.

```bash
docker compose -f docker/docker-compose.yml up -d mysql redis kafka
cd ewallet-backend
./mvnw spring-boot:run
```

Ứng dụng chạy tại `http://localhost:8080`, Swagger UI tại `http://localhost:8080/swagger-ui.html`.

---

## 6. Cấu hình Production (`prod` profile)

Tham khảo file mẫu [docker/.env.example](docker/.env.example). Khi chạy với `SPRING_PROFILES_ACTIVE=prod`:
- Flyway chỉ chạy `classpath:db/migration` (`V1` schema + `V2` ví hệ thống), **không** nạp tài khoản demo (`V3`).
- Swagger UI & `/v3/api-docs` mặc định tắt (`SWAGGER_ENABLED=false`).
- `ProductionSecurityValidator` từ chối khởi động nếu thiếu hoặc dùng giá trị dev mặc định cho `JWT_SECRET`, `QR_SECRET`, `VNPAY_TMN_CODE`, `VNPAY_HASH_SECRET`, hoặc `CORS_ALLOWED_ORIGINS=*`.

---

## 7. Dữ liệu khởi tạo & Tài khoản thử nghiệm

Khi chạy ở profile mặc định (`dev` / `test`), Flyway nạp dữ liệu mẫu từ [V2__seed_system_wallet.sql](ewallet-backend/src/main/resources/db/migration/V2__seed_system_wallet.sql) và [V3__seed_demo_accounts.sql](ewallet-backend/src/main/resources/db/seed/V3__seed_demo_accounts.sql):

| ID User | Số điện thoại | Họ và tên | Số dư ban đầu | Mã PIN mặc định | Vai trò |
| :---: | :---: | :--- | :---: | :---: | :--- |
| `1` | `0000000000` | `SYSTEM_USER` | `1,000,000,000,000 VND` | *(Không có)* | Ví dự trữ hệ thống (Top-up / Withdraw) |
| `2` | `0901234567` | `Nguyen Van A` | `1,000,000 VND` | `123456` | Tài khoản thử nghiệm A (Dev/Test only) |
| `3` | `0987654321` | `Tran Thi B` | `500,000 VND` | `123456` | Tài khoản thử nghiệm B (Dev/Test only) |

> Mẹo demo nhanh: Có thể đăng ký tài khoản mới bất kỳ qua `POST /api/v1/auth/register` rồi cài PIN tại `POST /api/v1/users/pin`.

---

## 8. Kiểm thử & CI/CD

- **Chạy Unit & In-Memory Integration Tests (399 tests, không cần Docker):**
  ```bash
  cd ewallet-backend
  ./mvnw clean test
  ```
- **Chạy toàn bộ kèm Testcontainers Integration Tests trên MySQL 8 & Redis 7 thật (cần Docker đang chạy):**
  ```bash
  cd ewallet-backend
  ./mvnw clean verify
  ```
- **GitHub Actions CI:** Workflow [.github/workflows/ci.yml](.github/workflows/ci.yml) tự động kiểm tra cấu hình Docker Compose, chạy `./mvnw clean verify` (cả Surefire lẫn Testcontainers Failsafe), và build Docker image trên mỗi push/PR vào `main`.

---

## 9. Lộ trình phát triển (Roadmap)

- [x] **Giai đoạn A (Core Engine):** Double-Entry Ledger, P2P Transfer chống deadlock, Redis Idempotency, VNPay Top-up 2-Phase.
- [x] **Giai đoạn B (Auth & Security):** Spring Security JWT, Refresh Token Rotation + Grace Period, Redis Blacklist, Brute-force Protection, Đổi PIN.
- [x] **Giai đoạn C (Client APIs & Operations):** Rút tiền, QR Transfer ký số, Lịch sử giao dịch phân trang, Kafka + SSE Notifications, Flyway, Actuator, Docker & CI.
- [ ] **Giai đoạn D (Mobile Client):** Xây dựng ứng dụng **Flutter** trong `ewallet-mobile/` theo kế hoạch triển khai trên nhánh `feature/phase-d-flutter-mobile`.
