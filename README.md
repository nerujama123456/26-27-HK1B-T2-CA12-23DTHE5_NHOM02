# Ứng dụng Chat tích hợp Truyền tệp tin 1-1 (Java TCP Socket) — Đợt 2 (`v2.0-final`)

Đồ án học phần Lập trình mạng — **Lớp `22DTHH3` — Nhóm 02**

## Thành viên & Phân công 2 đợt
| Đợt | Phùng Văn Hiếu (`2280600974`) | Phan Văn Thắng (`2280603010`) | Mốc (`Tag`) |
|---|---|---|---|
| **Đợt 1** | `feature/server-core`: `FileRelayManager.java`, `ChatServer.java` | `feature/client-gui`: `ChatClient.java`, `ClientGUI.java` | `v1.0-mvp` |
| **Đợt 2** | `feature/server-sha256`: Nâng `split` lên 5, chuyển tiếp `sha256` trong `FILE_REQ`/`FILE_OFFER` | `feature/client-sha256`: Tính & đối chiếu SHA-256 *single-pass*, hiển thị hash và `formatFileSize` | `v2.0-final` |

## Kiến trúc Kênh song song & SHA-256
- **Cổng `5000` (Control Channel):** Đăng nhập, cập nhật danh sách online, chat phòng chung / riêng UTF-8, điều phối bắt tay truyền file kèm mã băm SHA-256.
- **Cổng `5001` (Data Channel):** Ghép cặp `SENDER`/`RECEIVER` theo `transferId` và trung chuyển byte theo khối `64 KB`.
- **SHA-256 *single-pass*:** Bên gửi băm file trước khi phát `FILE_REQ`; bên nhận cập nhật `MessageDigest` ngay trong vòng lặp nhận byte và đối chiếu kích thước + mã băm khi hoàn tất.

## Giao thức trên Control Channel
- `LOGIN|username` / `LOGIN_OK|username` / `LOGIN_FAIL|reason`
- `USER_LIST|u1,u2,...`
- `MSG|receiver|content` (Server phát lại `MSG|sender|receiver|content`)
- `FILE_REQ|receiver|fileName|fileSize|sha256`
- `FILE_OFFER|sender|fileName|fileSize|transferId|sha256`
- `FILE_ACCEPT|sender|transferId` / `FILE_START_SEND|transferId|receiver|fileName`
- `FILE_REJECT|sender|transferId` / `FILE_REJECTED|receiver|fileName`

## Cách chạy & kiểm thử
1. Chạy `chatapp.ChatServer` trước (mở cổng `5000` và `5001`).
2. Chạy `chatapp.ClientGUI` trên 2 cửa sổ (`127.0.0.1`) hoặc 2 máy qua LAN / ZeroTier (nhập IP máy chạy Server).
3. Chọn 1 người dùng cụ thể bên trái -> **Gui File (1-1)** -> vừa truyền file nặng vừa nhắn tin để kiểm chứng Kênh song song không bị nghẽn -> xem thông báo `[TOAN VEN OK]` khi hoàn tất.
