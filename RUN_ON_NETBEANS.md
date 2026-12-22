# Hướng dẫn chạy Go Foody Microservices bằng NetBeans + MySQL

Phiên bản **v2.0** đã tách thành **multi-module Maven** gồm 1 thư viện `common` và 7 Quarkus microservices (`api-gateway`, `identity-service`, `catalog-service`, `order-service`, `review-service`, `chatbot-service`, `web-ui`).

---

## 1. Chuẩn bị MySQL (Database per Service)

Mở **MySQL Workbench** (hoặc dùng container `mysql` qua `docker compose up -d mysql`) và chạy file `database/create_database.sql`:

```sql
CREATE DATABASE IF NOT EXISTS identity_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS catalog_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS order_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS engagement_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

> Không cần tạo bảng thủ công — mỗi service sẽ tự tạo bảng và seed dữ liệu mẫu khi khởi động.

## 2. Kiểm tra cấu hình kết nối MySQL

Mặc định các service kết nối tới `127.0.0.1:3307` (`root` / `gofoody123`, tương thích container `gofoody-mysql`).

Nếu bạn dùng **XAMPP / MySQL Workbench** ở cổng `3306` với mật khẩu khác, sửa trong 4 file sau:
- `identity-service/src/main/resources/application.properties`
- `catalog-service/src/main/resources/application.properties`
- `order-service/src/main/resources/application.properties`
- `review-service/src/main/resources/application.properties`

Ví dụ:
```properties
quarkus.datasource.username=${DB_USERNAME:root}
quarkus.datasource.password=${DB_PASSWORD:123456}
quarkus.datasource.jdbc.url=${DB_URL:jdbc:mysql://127.0.0.1:3306/identity_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true}
```
*(Đổi tên DB tương ứng cho `catalog_db`, `order_db`, `engagement_db`.)*

## 3. Mở project và cài module `common` trong NetBeans

1. **File → Open Project** → chọn thư mục gốc `gofoody-quarkus-final`.
2. Tích chọn **Open Required Projects** để NetBeans mở luôn 8 module con.
3. Chuột phải project gốc (`Go Foody - Microservices Parent`) → **Run Maven → Goals...**
   - Nhập: `install -DskipTests`
   - Bấm **OK** (chỉ cần chạy lần đầu hoặc khi sửa module `common`).

## 4. Chạy các microservices

### Cách nhanh nhất (khuyến nghị)
Mở Terminal (hoặc Git Bash / WSL) tại thư mục gốc dự án:

- **Chạy bằng Docker Compose** (không cần mở từng service):
  ```bash
  docker compose up -d --build
  ```
- **Chạy local bằng script** (Linux/macOS):
  ```bash
  ./scripts/start-all.sh
  ```

### Chạy từng service bằng NetBeans (`quarkus:dev`)
Chuột phải từng module theo thứ tự dưới đây → **Run Maven → Goals...** → nhập `quarkus:dev` → bấm **OK**:

1. `identity-service` (port **8081**)
2. `catalog-service` (port **8082**)
3. `review-service` (port **8084**)
4. `order-service` (port **8083**)
5. `chatbot-service` (port **8085**)
6. `web-ui` (port **8086**)
7. `api-gateway` (port **8080**)

## 5. Mở website & kiểm tra hệ thống

- **Website (qua API Gateway):** http://localhost:8080
- **Kiểm tra trạng thái toàn cụm:** http://localhost:8080/api/gateway/health
- **Swagger UI từng service:** `http://localhost:8080/swagger-ui`, `8081`, `8082`, `8083`, `8084`, `8085`, `8086`

## 6. Tài khoản mẫu

```text
Admin               : admin / 123
Manager             : manager / 123456
Customer            : customer / 123456
Customer gốc Python : kg28 / Jammu@123
```

## 7. Xử lý lỗi thường gặp

- **Lỗi `Port(s) already bound: 8080: Address already in use`:**
  Dừng container/process cũ đang chiếm cổng (ví dụ `docker stop gofoody-backend` hoặc `./scripts/stop-all.sh`).
- **Lỗi không kết nối được MySQL:**
  Kiểm tra MySQL đã chạy chưa, đúng port (`3307` cho Docker MySQL, `3306` cho XAMPP/Workbench) và đúng mật khẩu.
- **Chatbot chưa có dữ liệu món ăn (`storeSize: 0`):**
  Đảm bảo `catalog-service` (8082) đã chạy trước khi `chatbot-service` (8085) khởi động; sau đó đăng nhập Admin và gọi `POST /api/chatbot/refresh` (kèm Bearer token) hoặc hỏi lại chatbot để tự đồng bộ.
