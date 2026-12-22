# 🍔 Go Foody v2.0 — Hệ thống đặt đồ ăn trực tuyến (Microservices + AI RAG)

Dự án **Go Foody** được xây dựng theo kiến trúc **Microservices** trên **Java 17 & Quarkus 3.15.3**, áp dụng mô hình **Database per Service (MySQL 8.0)**, **API Gateway**, **JWT (HS256)**, **PBKDF2 Password Hashing**, **Transactional Outbox**, **Idempotency**, **Timeout / Retry / Circuit Breaker**, **Prometheus + Grafana**, và **AI Chatbot tư vấn món ăn bằng RAG**.

---

## 🏗️ Kiến trúc tổng thể

```text
                        ┌──────────────────────────────────┐
   Browser / Client ───►│     api-gateway (port 8080)      │
                        │  JWT · Rate Limit · Trace ID     │
                        │  Reverse Proxy · /api/gateway/*  │
                        └───────────────┬──────────────────┘
          ┌─────────────┬───────────────┼───────────────┬──────────────┬────────────┐
          ▼             ▼               ▼               ▼              ▼            ▼
   ┌────────────┐ ┌───────────┐  ┌────────────┐  ┌───────────┐  ┌───────────┐ ┌──────────┐
   │  web-ui    │ │ identity  │  │  catalog   │  │   order   │  │  review   │ │ chatbot  │
   │  :8086     │ │  :8081    │  │   :8082    │  │   :8083   │  │   :8084   │ │  :8085   │
   │ SSR + SPA  │ │ Auth/JWT  │  │ Rest/Menu  │  │ Cart/Ord  │  │ Rev/Noti  │ │ RAG/LLM  │
   └────────────┘ └─────┬─────┘  └─────┬──────┘  └─────┬─────┘  └─────┬─────┘ └────▲─────┘
                        │              │               │              │            │
                   identity_db    catalog_db       order_db     engagement_db   In-memory
                                       │               │              ▲        VectorStore
                                       │               └──Outbox──────┘            │
                                       └──────────────────Outbox───────────────────┘
                                          MenuItemChanged / OrderPlaced Events
```

### Danh sách module & cổng

| Module | Port | Database | Trách nhiệm chính |
|---|---|---|---|
| `common` | *(lib)* | — | Thư viện dùng chung: `JwtUtil` (HS256), `PasswordUtil` (PBKDF2), `ResilientHttpClient` (timeout, retry, circuit breaker), `Headers`, `Events`. |
| `api-gateway` | `8080` | Không | Điểm vào duy nhất cho trình duyệt & API client. Định tuyến `/api/**` tới service đích, `/` & `/static/**` tới `web-ui`, xác thực JWT (Bearer / cookie), gắn `X-Correlation-Id`, rate limiting theo IP, chặn `/internal/**`, tổng hợp `/api/gateway/health`. |
| `identity-service` | `8081` | `identity_db` | Quản lý `app_users`, băm mật khẩu PBKDF2WithHmacSHA256, đăng ký, đăng nhập, cấp phát & kiểm tra JWT. |
| `catalog-service` | `8082` | `catalog_db` | Quản lý `restaurants`, `menu_items`, `outbox_events`. Ghi nhận sự kiện `MenuItemChanged` qua Transactional Outbox và đồng bộ sang `chatbot-service`. Lấy rating trung bình từ `review-service` (fallback về giá trị lưu sẵn). |
| `order-service` | `8083` | `order_db` | Quản lý `cart_items`, `orders`, `order_items` (snapshot giá), `outbox_events`. Xác minh giá/tính khả dụng món ăn qua REST `catalog-service`, hỗ trợ `Idempotency-Key` chống đặt trùng, phát sự kiện `OrderPlaced` sang `review-service`. |
| `review-service` | `8084` | `engagement_db` | Quản lý `reviews`, `messages`, `notifications`, `processed_events` (consumer idempotent cho sự kiện `OrderPlaced`). |
| `chatbot-service` | `8085` | Không (Index in-memory) | AI Chatbot RAG: lấy menu qua REST API `catalog-service`, cập nhật khi nhận sự kiện `MenuItemChanged`, tìm kiếm TF-IDF + cosine + từ đồng nghĩa Anh–Việt + `SearchFilter` (khu vực, khoảng giá), gọi LLM OpenAI-compatible (hoặc context-only fallback). |
| `web-ui` | `8086` | Không | Lớp giao diện SSR HTML + `ChatbotWidget` + tài nguyên tĩnh (`/static/**`). Mọi cuộc gọi dữ liệu đều đi qua `api-gateway`, lưu JWT trong cookie `HttpOnly` (`gf_token`). |

---

## 📁 Cấu trúc thư mục

```text
gofoody-quarkus-final/
├── pom.xml                       # Parent Maven POM (multi-module)
├── common/                       # Thư viện dùng chung (JWT, PBKDF2, HTTP Resilient, Events)
├── api-gateway/                  # Port 8080 — API Gateway & Reverse Proxy
├── identity-service/             # Port 8081 — Auth, User, JWT (identity_db)
├── catalog-service/              # Port 8082 — Restaurant, Menu, Outbox (catalog_db)
├── order-service/                # Port 8083 — Cart, Order, Snapshot, Outbox (order_db)
├── review-service/               # Port 8084 — Review, Message, Notification (engagement_db)
├── chatbot-service/              # Port 8085 — RAG TF-IDF + SearchFilter + LLM
├── web-ui/                       # Port 8086 — SSR HTML, ChatbotWidget, static assets
├── database/
│   └── create_database.sql       # Tạo 4 database: identity_db, catalog_db, order_db, engagement_db
├── monitoring/
│   ├── docker-compose.yml        # Prometheus (9090) + Grafana (3000)
│   ├── prometheus/prometheus.yml # Scrape /q/metrics của cả 7 services
│   └── grafana/provisioning/     # Tự động khai báo datasource Prometheus
├── scripts/
│   ├── start-all.sh              # Build & chạy cả 7 services local
│   └── stop-all.sh               # Dừng cả 7 services local
├── Dockerfile                    # Build mặc định api-gateway
├── Dockerfile.service            # Multi-stage Dockerfile dùng chung (--build-arg SERVICE=...)
├── docker-compose.yml            # MySQL 8.0 + 7 microservices
├── .env.example                  # Mẫu biến môi trường
├── README.md
└── RUN_ON_NETBEANS.md            # Hướng dẫn chạy bằng NetBeans / IDE
```

---

## 🚀 Cách chạy dự án

### Yêu cầu
- **JDK 17+**
- **Maven 3.9+** (nếu chạy local)
- **MySQL 8.0** (hoặc **Docker + Docker Compose**)

---

### Cách 1: Chạy toàn bộ bằng Docker Compose (Khuyên dùng)

```bash
# (Tùy chọn) Tạo file .env để cấu hình LLM API key hoặc JWT_SECRET
cp .env.example .env

# Build và khởi chạy MySQL + 7 microservices
docker compose up -d --build

# Xem trạng thái container
docker compose ps
```

Truy cập:
- **Website (qua API Gateway):** http://localhost:8080
- **Kiểm tra sức khỏe toàn cụm:** http://localhost:8080/api/gateway/health
- **Swagger UI từng service:** `http://localhost:<PORT>/swagger-ui` (8080–8086)
- **Metrics Prometheus từng service:** `http://localhost:<PORT>/q/metrics` (8080–8086)

Dừng cụm:
```bash
docker compose down
```

---

### Cách 2: Chạy local bằng script (`start-all.sh`)

Đảm bảo MySQL đang chạy tại `127.0.0.1:3307` (root / `gofoody123`) — hoặc chạy riêng MySQL bằng Docker:

```bash
docker compose up -d mysql
```

Sau đó build và khởi chạy đồng thời 7 services:

```bash
./scripts/start-all.sh
```

Xem log từng service tại `logs/<service-name>.log`. Dừng tất cả bằng:

```bash
./scripts/stop-all.sh
```

> Mỗi service đều cấu hình `createDatabaseIfNotExist=true` nên bảng và dữ liệu mẫu sẽ tự khởi tạo ở lần chạy đầu tiên (hoặc có thể chạy trước file `database/create_database.sql`).

---

### Cách 3: Chạy từng service ở chế độ dev (`quarkus:dev`)

Đầu tiên cài module `common` vào local Maven repo:
```bash
mvn -pl common install -DskipTests
```

Sau đó mở các terminal riêng (hoặc dùng NetBeans — xem [RUN_ON_NETBEANS.md](RUN_ON_NETBEANS.md)):
```bash
mvn -pl identity-service quarkus:dev   # :8081
mvn -pl catalog-service quarkus:dev    # :8082
mvn -pl review-service quarkus:dev     # :8084
mvn -pl order-service quarkus:dev      # :8083
mvn -pl chatbot-service quarkus:dev    # :8085
mvn -pl web-ui quarkus:dev             # :8086
mvn -pl api-gateway quarkus:dev        # :8080
```

Nếu MySQL của bạn dùng cổng `3306` (XAMPP/Workbench) hoặc mật khẩu khác, truyền biến môi trường trước khi chạy:
```bash
export DB_URL="jdbc:mysql://127.0.0.1:3306/{db_name}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true"
export DB_USERNAME=root
export DB_PASSWORD=your_password
```
(Hoặc chỉnh trực tiếp `quarkus.datasource.*` trong `application.properties` của 4 service có DB: `identity-service`, `catalog-service`, `order-service`, `review-service`.)

---

### Khởi chạy giám sát Prometheus & Grafana

```bash
cd monitoring
docker compose up -d
```

- **Prometheus:** http://localhost:9090 (Status → Targets sẽ hiển thị cả 7 microservices)
- **Grafana:** http://localhost:3000 (`admin` / `admin123`, datasource Prometheus được provision tự động)

---

## 🔐 Tài khoản mẫu

Mật khẩu được **băm bằng PBKDF2WithHmacSHA256 kèm salt ngẫu nhiên** khi seed vào `identity_db`:

| Vai trò | Username | Password |
|---|---|---|
| Admin | `admin` | `123` |
| Manager | `manager` | `123456` |
| Customer | `customer` | `123456` |
| Tương thích dữ liệu cũ | `kg28` | `Jammu@123` |

---

## 🔌 Bảng định tuyến API qua Gateway (`http://localhost:8080`)

| Đường dẫn | Service đích | Ghi chú |
|---|---|---|
| `GET /api/gateway/health` | `api-gateway` | Kiểm tra tổng hợp 6 service phía sau |
| `GET /api/gateway/routes` | `api-gateway` | Xem bảng định tuyến |
| `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me` | `identity-service` | Cấp & xác thực JWT HS256 |
| `GET /api/users`, `GET /api/users/{id}`, `GET /api/users/count` | `identity-service` | `GET /api/users` yêu cầu `ADMIN` |
| `GET/POST /api/restaurants`, `GET /api/restaurants/{id}`, `GET /api/restaurants/{id}/menu` | `catalog-service` | `POST` yêu cầu `MANAGER`/`ADMIN` |
| `GET/POST /api/menu`, `GET/DELETE /api/menu/{id}`, `PUT /api/menu/{id}/price` | `catalog-service` | Thay đổi menu phát sự kiện `MenuItemChanged` |
| `GET/DELETE /api/cart`, `POST /api/cart/items`, `DELETE /api/cart/items/{id}` | `order-service` | Yêu cầu JWT; xác minh giá từ `catalog-service` |
| `GET/POST /api/orders`, `PUT /api/orders/{id}/status` | `order-service` | Hỗ trợ header `Idempotency-Key`; phát `OrderPlaced` |
| `GET /api/stats` | `order-service` | Tổng hợp thống kê từ Identity + Catalog + Order |
| `GET/POST /api/reviews`, `GET /api/reviews/summary` | `review-service` | `POST` yêu cầu JWT |
| `GET/POST /api/messages`, `PUT /api/messages/{id}/respond` | `review-service` | Quản trị yêu cầu `ADMIN` |
| `GET /api/notifications` | `review-service` | Thông báo đơn hàng từ sự kiện `OrderPlaced` (`ADMIN`/`MANAGER`) |
| `POST /api/chatbot/ask`, `GET /api/chatbot/health`, `POST /api/chatbot/refresh` | `chatbot-service` | `refresh` yêu cầu `ADMIN`/`MANAGER` |
| `/internal/**` | *(bị chặn)* | Gateway trả `403 Forbidden` cho client bên ngoài |
| `/**`, `/static/**` | `web-ui` | Giao diện HTML + tài nguyên tĩnh |

---

## 🤖 Cấu hình AI Chatbot RAG

`chatbot-service` hoạt động ngay cả khi **không có API key** (chế độ context-only fallback), và hỗ trợ lọc thông minh theo **khu vực** (`TLY`, `KANNUR`, `CALICUT`) và **khoảng giá** (ví dụ: `"có món gà dưới 200 ở KANNUR không?"`).

Để bật sinh câu trả lời bằng LLM (OpenAI / OpenRouter / Ollama), đặt biến môi trường (không commit key vào git):

```bash
export CHATBOT_LLM_API_KEY=sk-xxxxxxxxxxxxxxxx
export CHATBOT_LLM_BASE_URL=https://api.openai.com/v1
export CHATBOT_LLM_MODEL=gpt-4o-mini
```

Hoặc cấu hình trong `.env` khi chạy Docker Compose.

Ví dụ gọi nhanh:
```bash
curl -X POST http://localhost:8080/api/chatbot/ask \
  -H "Content-Type: application/json" \
  -d '{"question":"có món gà dưới 200 không"}'
```

---

## 🔒 Bảo mật & Độ tin cậy đã áp dụng

- **Password hashing**: `PBKDF2WithHmacSHA256` + salt 16 byte ngẫu nhiên (không lưu mật khẩu thuần).
- **JWT (HS256)** + cookie `HttpOnly`, `SameSite=Lax` (`gf_token`) thay cho cookie `uid` thô.
- **Kiểm tra phân quyền ở server** tại cả `api-gateway` và từng microservice đích.
- **Chặn endpoint nội bộ (`/internal/**`)** qua Gateway + bảo vệ bằng `X-Internal-Token`.
- **Database per Service**: 4 schema độc lập (`identity_db`, `catalog_db`, `order_db`, `engagement_db`), không JOIN xuyên DB.
- **Transactional Outbox + Idempotent Consumers** cho `MenuItemChanged` và `OrderPlaced`.
- **Idempotency-Key** khi tạo đơn hàng (`POST /api/orders`).
- **Timeout + Retry + Circuit Breaker** (`ResilientHttpClient`) cho giao tiếp đồng bộ giữa các service.
- **Correlation ID (`X-Correlation-Id`)** tự động gắn và truyền xuyên suốt request/response.
- **Fix đường dẫn ảnh tĩnh** có khoảng trắng hoặc ký tự `&` thông qua `Html.imgUrl(...)`.
