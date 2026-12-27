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
| --- | --- | --- | --- |
| 2280600974 | Phùng Văn Hiếu (Nhóm trưởng) | Khởi tạo repository, `.gitignore`, tài liệu `README.md`; thiết kế kiến trúc Dual-Channel; cài đặt `FileRelayManager.java` và `ChatServer.java` (cổng `5000` & `5001`); nâng cấp chuyển tiếp trường `sha256` trong `FILE_REQ`/`FILE_OFFER`; review chéo PR & tổng hợp báo cáo | `#1` *(Đợt 1 - server core)*, `#55` *(Đợt 2 - server SHA-256 & docs)* |
| 2280603010 | Phan Văn Thắng (Thành viên 2) | Cài đặt `ChatClient.java` và giao diện Java Swing `ClientGUI.java` (UTF-8, `JProgressBar`, `ClientListener`); tích hợp tính & kiểm tra toàn vẹn SHA-256 *single-pass*, hàm `formatFileSize`; review chéo PR & kiểm thử liên máy qua LAN/ZeroTier | `#2` *(Đợt 1 - client GUI)*, `#6` *(Đợt 2 - client SHA-256 & test)* |

---

## 2. Kiến trúc Kênh song song (Dual-Channel) & SHA-256

Hệ thống tách biệt hai kết nối TCP để tránh hiện tượng nghẽn cổ chai (*Head-of-Line Blocking*) khi gửi tệp dung lượng lớn trong lúc đang nhắn tin:

- **Cổng `5000` (Control Channel):** Đăng nhập, kiểm tra trùng tên, cập nhật danh sách trực tuyến, chat phòng chung (`ALL`), chat riêng 1-1 mã hóa UTF-8 và trao đổi các lệnh bắt tay truyền tệp kèm mã băm SHA-256.
- **Cổng `5001` (Data Channel):** Chỉ mở kết nối phụ khi bên nhận chấp nhận; ghép cặp `SENDER` / `RECEIVER` theo mã phiên `transferId` và trung chuyển dữ liệu nhị phân theo từng khối cố định **64 KB** (`byte[65536]`).
- **SHA-256 *single-pass*:** Bên gửi băm tệp gốc bằng `java.security.MessageDigest` trước khi gửi `FILE_REQ`; bên nhận cập nhật `digest.update()` ngay trong vòng lặp đọc luồng byte và đối chiếu đồng thời kích thước tệp + chuỗi băm 64 ký tự hex.

---

## 3. Đặc tả Giao thức (Control Channel - cổng `5000`)

| Lệnh | Chiều | Cú pháp | Ý nghĩa |
| --- | --- | --- | --- |
| `LOGIN` | Client → Server | `LOGIN\|username` | Đăng nhập và đăng ký tên người dùng |
| `LOGIN_OK` / `LOGIN_FAIL` | Server → Client | `LOGIN_OK\|username` / `LOGIN_FAIL\|reason` | Phản hồi kết quả đăng nhập |
| `USER_LIST` | Server → Client | `USER_LIST\|u1,u2,...` | Phát danh sách người dùng đang online |
| `MSG` | Client ↔ Server | `MSG\|receiver\|content` / `MSG\|sender\|receiver\|content` | Gửi và chuyển tiếp tin nhắn UTF-8 (`ALL` hoặc riêng 1-1) |
| `FILE_REQ` | Client → Server | `FILE_REQ\|receiver\|fileName\|fileSize\|sha256` | Yêu cầu truyền tệp 1-1 kèm mã băm SHA-256 |
| `FILE_OFFER` | Server → Client | `FILE_OFFER\|sender\|fileName\|fileSize\|transferId\|sha256` | Chuyển lời mời nhận tệp tới người nhận |
| `FILE_ACCEPT` | Client → Server | `FILE_ACCEPT\|sender\|transferId` | Bên nhận đồng ý và mở kênh Data (`RECEIVER\|id`) |
| `FILE_START_SEND` | Server → Client | `FILE_START_SEND\|transferId\|receiver\|fileName` | Báo bên gửi mở kênh Data (`SENDER\|id`) |
| `FILE_REJECT` / `FILE_REJECTED` | Hai chiều | `FILE_REJECT\|sender\|transferId` | Từ chối nhận tệp và giải phóng phiên |
| `SYS` | Server → Client | `SYS\|message` | Thông báo trạng thái hệ thống |

*(Trên **Data Channel - cổng `5001`**, hai bên gửi header `SENDER\|transferId` hoặc `RECEIVER\|transferId` qua `DataOutputStream.writeUTF()` trước khi đẩy luồng byte nhị phân.)*

---

## 4. Hướng dẫn Cài đặt & Chạy thử

- **Yêu cầu:** JDK 8 trở lên (nhóm sử dụng Apache NetBeans IDE 22 với JDK 22, Encoding UTF-8).
- **Cấu trúc mã nguồn:**

  ```text
  src/
  └── chatapp/
      ├── FileRelayManager.java
      ├── ChatServer.java
      ├── ChatClient.java
      └── ClientGUI.java
  ```

- **Các bước chạy:**
  1. Khởi chạy `chatapp.ChatServer` trước (mở đồng thời cổng TCP `5000` và `5001`).
  2. Khởi chạy `chatapp.ClientGUI` trên hai cửa sổ (`127.0.0.1`) hoặc hai máy tính khác nhau cùng mạng LAN / ZeroTier (nhập địa chỉ IP máy chạy `ChatServer`, mở tường lửa cho TCP `5000` và `5001` nếu cần).
  3. Chọn người nhận ở cột bên trái → bấm **Gui File (1-1)** → trong lúc thanh tiến trình chạy, tiếp tục nhắn tin qua lại để kiểm chứng kênh song song không nghẽn → xác nhận thông báo `[TOAN VEN OK]` khi hoàn tất.

---

## 5. Quy trình Làm việc nhóm trên Git/GitHub

- **Định danh cục bộ:** `git config --global user.name "MSSV_HoVaTen"` và email sinh viên khớp tài khoản GitHub.
- **Quản lý công việc:** Mọi đầu việc tạo **Issue** trước khi viết code, gán đúng **1 người**, gắn **Label** và **Milestone**.
- **Quy ước nhánh:** `feature/<MSSV>-issue-<Số_Issue>-<Tên_ngắn_gọn>` (nhánh `main` được bảo vệ, không push trực tiếp).
- **Conventional Commits:** `feat:`, `fix:`, `refactor:`, `docs:` kèm `.gitignore` chuẩn Java/NetBeans.
- **Pull Request:** Mô tả chi tiết thay đổi, đính kèm ảnh chụp màn hình chạy thực tế, thành viên khác **Review & Approve** trước khi Merge.
