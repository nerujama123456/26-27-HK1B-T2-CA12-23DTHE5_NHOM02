# Ứng dụng Chat tích hợp Truyền Tệp tin 1-1 (Java TCP Socket)

Đồ án học phần **Lập Trình Mạng Máy Tính** — Trường Đại học Công nghệ TP.HCM (**HUTECH**)  
- **Mã lớp học phần (Google Classroom):** `26-27-HK1B-T2-CA12-23DTHE5`
- **Lớp sinh hoạt:** `22DTHH3`
- **Mã nhóm:** `NHOM02`
- **Mã đề tài:** `IV` — Chatting, Instant Messaging
- **Giảng viên hướng dẫn:** ThS. Nguyễn Lê Văn

---

## 1. Bảng Ma trận Đóng góp Thành viên

| MSSV | Họ và Tên | Công việc đã thực hiện | Merge Requests / Pull Requests |
|---|---|---|---|
| 2280600974 | Phùng Văn Hiếu (Nhóm trưởng) | Khởi tạo repository, `.gitignore`, `README.md`; kiến trúc Dual-Channel (`5000`/`5001`); `FileRelayManager.java`, `ChatServer.java`; nâng cấp `CryptoUtil.java` (ECDH + AES-256-GCM), `UserStore.java` (Salted SHA-256), `ServerGUI.java`, hàng đợi gửi riêng `BlockingQueue`, Heartbeat `PING`/`PONG` & `LOGOUT` | `#1` *(Đợt 1)*, PR Đợt 2 Server, `#8` *(README)*, *(bổ sung số PR Đợt 3 sau khi merge)* |
| 2280603010 | Phan Văn Thắng (Thành viên 2) | `ChatClient.java` & `ClientGUI.java` (Java Swing, UTF-8, `JProgressBar`); SHA-256 *single-pass*, `formatFileSize`; nâng cấp hộp thoại Đăng nhập/Đăng ký, E2EE Data Channel, ghi file tạm `.part`, nút `Hủy File` (`FILE_CANCEL`), Heartbeat `PONG`, `Đăng xuất` (`LOGOUT`) & kiểm thử 2 máy qua ZeroTier | `#2` *(Đợt 1)*, PR Đợt 2 Client, *(bổ sung số PR Đợt 3 sau khi merge)* |

---

## 2. Kiến trúc Kênh song song & Các nâng cấp kỹ thuật (v3.0)

1. **Kênh song song (Dual-Channel TCP):**
   - **Cổng `5000` (Control Channel):** Trao đổi khóa **ECDH (`secp256r1`)** và mã hóa **AES-256-GCM** toàn bộ dòng lệnh/chat UTF-8; xử lý qua `BufferedReader`/`PrintWriter` nên không dính giới hạn `65.535 byte` của `writeUTF()`.
   - **Cổng `5001` (Data Channel):** Truyền tệp nhị phân theo từng khối **64 KB** (`byte[65536]`) mã hóa **End-to-End AES-256-GCM** (Server chỉ trung chuyển khung byte mã hóa, không đọc được nội dung tệp).
2. **Xác thực tài khoản & Bảo mật:**
   - Đăng ký / Đăng nhập bằng mật khẩu lưu dạng **Salted SHA-256** (`username:saltHex:sha256Hex`) trong tệp cục bộ `users.db` (đã thêm vào `.gitignore`).
   - Chặn trùng tên, tên dành riêng (`ALL`, `SYSTEM`) và đăng nhập đồng thời hai nơi cùng tài khoản.
3. **Độ tin cậy đa luồng & Trải nghiệm sử dụng:**
   - **Hàng đợi gửi riêng (`LinkedBlockingQueue<String>` + Writer Thread):** Chống xen lẫn luồng khi nhiều tiểu trình cùng gửi dữ liệu tới một Client.
   - **Heartbeat (`PING`/`PONG`):** Server gửi `PING` mỗi `5` giây và tự đóng kết nối Client im lặng quá `15` giây (phát hiện đứt cáp âm thầm).
   - **Hủy truyền file giữa chừng (`FILE_CANCEL`):** Có nút **Hủy File**, ghi tạm sang `.part` và tự xóa tệp dở dang khi hủy hoặc lỗi kiểm tra SHA-256.
   - **Giao diện quản lý Server (`ServerGUI.java`):** Theo dõi người dùng online, độ trễ Ping (ms), nút **Kick**, bảng phiên truyền file trực tiếp và **Nhật ký hoạt động (Activity Log)**.
   - **Lệnh `LOGOUT` tường minh:** Nút **Đăng xuất** gửi `LOGOUT` sạch sẽ trước khi đóng socket.

---

## 3. Đặc tả Giao thức v3.0 (Control Channel - cổng `5000`)

Sau bước bắt tay `KEY_EXCHANGE|<publicKeyBase64>` không mã hóa, **mọi lệnh dưới đây đều được mã hóa `AES-256-GCM` và mã Base64 trên một dòng**:

| Lệnh | Chiều | Cú pháp | Ý nghĩa |
|---|---|---|---|
| `AUTH_REGISTER` / `AUTH_LOGIN` | C → S | `AUTH_LOGIN\|user\|pass` | Đăng ký / đăng nhập tài khoản |
| `AUTH_OK` / `AUTH_FAIL` | S → C | `AUTH_OK\|user` / `AUTH_FAIL\|reason` | Kết quả xác thực |
| `PING` / `PONG` | S ↔ C | `PING\|ts` / `PONG\|ts` | Heartbeat phát hiện mất kết nối |
| `LOGOUT` | C → S | `LOGOUT` | Đăng xuất tường minh |
| `USER_LIST` | S → C | `USER_LIST\|u1,u2,...` | Phát danh sách người dùng trực tuyến |
| `MSG` | C ↔ S | `MSG\|to\|content` / `MSG\|from\|to\|content` | Chat phòng chung (`ALL`) hoặc riêng 1-1 |
| `FILE_REQ` | C → S | `FILE_REQ\|to\|name\|size\|sha256\|pubA` | Yêu cầu gửi file kèm SHA-256 & khóa ECDH |
| `FILE_PENDING` | S → C | `FILE_PENDING\|id\|to\|name` | Báo mã `transferId` cho người gửi |
| `FILE_OFFER` | S → C | `FILE_OFFER\|from\|name\|size\|id\|sha256\|pubA` | Mời người nhận chấp nhận file |
| `FILE_ACCEPT` | C → S | `FILE_ACCEPT\|from\|id\|pubB` | Chấp nhận nhận file kèm khóa ECDH |
| `FILE_START_SEND` | S → C | `FILE_START_SEND\|id\|to\|name\|pubB` | Báo người gửi bắt đầu truyền E2EE |
| `FILE_REJECT` / `FILE_REJECTED` | Hai chiều | `FILE_REJECT\|from\|id` | Từ chối nhận file |
| `FILE_CANCEL` / `FILE_CANCELLED` | Hai chiều | `FILE_CANCEL\|peer\|id` | Hủy phiên truyền file giữa chừng |
| `SYS` | S → C | `SYS\|message` | Thông báo hệ thống |

*(Kênh Data cổng `5001`: gửi header `SENDER\|id` hoặc `RECEIVER\|id` bằng `writeUTF()`, sau đó trao đổi từng khung `[int frameLen][IV(12B) + Ciphertext + Tag(16B)]`.)*

---

## 4. Cấu trúc mã nguồn & Cách chạy

```text
src/chatapp/
├── CryptoUtil.java         # ECDH, AES-256-GCM, Salted SHA-256 & SHA-256 file
├── UserStore.java          # Lưu trữ tài khoản users.db (Salted SHA-256)
├── FileRelayManager.java   # Kênh Data :5001 (E2EE relay + hủy phiên)
├── ChatServer.java         # Kênh Control :5000 (Queue, Heartbeat, Auth, LOGOUT)
├── ServerGUI.java          # Giao diện quản lý Server (log, online, Kick, file)
├── ChatClient.java         # Xử lý mạng Client (E2EE, Queue, PONG, .part, cancel)
└── ClientGUI.java          # Giao diện Client (Login/Register, Chat, Hủy File)
```

1. **Biên dịch bằng dòng lệnh (tuỳ chọn):** `javac -encoding UTF-8 -d build src/chatapp/*.java`
2. **Chạy Server có giao diện quản lý:** `chatapp.ServerGUI` *(hoặc bản console: `chatapp.ChatServer`)*
3. **Chạy Client trên từng máy:** `chatapp.ClientGUI` → lần đầu bấm **Đăng ký mới**, các lần sau bấm **Đăng nhập**.
