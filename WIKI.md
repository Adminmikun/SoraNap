# WIKI - Hướng dẫn sử dụng & Cấu hình SoraNap v1.2.2

## 1. Lệnh `/napthongbao` (Chỉ Chat, Giờ Việt Nam UTC+7)

Cú pháp: **`/napthongbao "<nội dung>" <time> <số_giây_hoặc_số_lần>`** (viết tắt **`/ntb`**)

- **`"<nội dung>"`**: Bọc trong dấu ngoặc kép `"..."`, hỗ trợ mã màu `&`.
- **`<time>`** (theo **giờ Việt Nam UTC+7**):
  - Thời lượng: `30m` (30 phút), `2h` (2 giờ), `1d` (1 ngày), `forever` (đến khi tắt).
  - Mốc giờ VN: `23:59` (hôm nay giờ VN), `25/12-23:59` hoặc `25/12 23:59`.
- **`<lặp lại>`**:
  - **Theo số giây**: `30s`, `60s`, `120s`, `5m` (nhắc đều đặn mỗi X giây cho đến khi hết giờ).
  - **Theo số lần**: `10` hoặc `10l` (tổng cộng phát đúng **10 lần** — lần 1 phát ngay, 9 lần còn lại chia đều trong khoảng `<time>`).

| Ví dụ lệnh | Kết quả |
| --- | --- |
| `/napthongbao "Đang có ưu đãi nạp +50% Coin!" 2h 60s` | Chạy 2 giờ, nhắc mỗi **60 giây** |
| `/napthongbao "X2 Nạp cuối tuần cực cháy!" 23:59 10` | Chạy đến **23:59 giờ VN**, phát đúng **10 lần** chia đều |
| `/napthongbao "&e&l+50% NẠP THẺ!" 25/12 23:59 10l` | Chạy đến **23:59 ngày 25/12 giờ VN**, phát đúng **10 lần** |
| `/napthongbao status` | Xem thông báo đang chạy, tiến độ lặp và giờ hết hạn VN |
| `/napthongbao stop` | Tắt thông báo ưu đãi nạp |

## 2. Lệnh quản trị nạp Coin & Buff 15 phút (`/nap`)

- `/nap admin give <player> <số_tiền>` — Cộng Coin (VD: `50k`, `100k`, `1m`), thông báo cả server và bật 3 hiệu ứng buff 15 phút.
- `/nap admin promo start <+50%|x2> [time]` / `stop` / `status` — Bật/tắt tự nhân Coin khuyến mãi khi Admin dùng lệnh give.
- `/nap admin status` / `clear` / `reload` — Xem buff, hủy sớm buff, hoặc tải lại `config.yml`.
- `/nap` — Người chơi thường xem nhanh thông báo ưu đãi & buff đang chạy.
