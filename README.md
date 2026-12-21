# SoraNap

Plugin thưởng nạp Coin và kích hoạt **Buff hiệu ứng toàn server** cho máy chủ Minecraft **SoraMC** (Paper / Purpur / Leaf `1.21+` – `26.2+`, Java 21/25, tương thích Java & Bedrock/Geyser).

## Tính năng chính

- **Lệnh quản trị độc quyền**: `/nap admin give <player> <số_tiền>` (chỉ Admin có quyền `soranap.admin` hoặc Console mới dùng được).
- **Nhận diện thông minh định dạng tiền VN**: `50k`, `100k`, `50000`, `50.000`, `1m`, `1.5tr`...
- **Tự động cộng Coin**: Tự tính Coin theo tỉ lệ cấu hình (`1000đ = 1 Coin`, hỗ trợ hệ số khuyến mãi `bonus-multiplier`) và chạy lệnh console (`PlayerPoints`, `CoinsEngine`, hoặc bất kỳ plugin Coin nào).
- **Buff toàn server 15 phút**: Mỗi lần có người nạp, hệ thống tự chọn ngẫu nhiên **3 hiệu ứng** (hoặc phát toàn bộ) từ danh sách 5 hiệu ứng (`Tốc Độ II`, `Hồi Máu III`, `Hấp Thụ II`, `May Mắn II`, `Nhảy Cao II`) trong 15 phút.
- **Thông báo nổi bật + BossBar + Title + Âm thanh**: Hiển thị đẹp trên cả Java lẫn Bedrock (Geyser), tự động cấp lại phần thời gian buff còn lại cho người mới vào hoặc vừa hồi sinh.
- **Ghi log lịch sử nạp bất đồng bộ**: Lưu tại `plugins/SoraNap/history.log` theo giờ Việt Nam (`UTC+7`).
- **Tích hợp PlaceholderAPI (tùy chọn)**: `%soranap_active%`, `%soranap_time_left%`, `%soranap_last_donor%`, `%soranap_effects%`.

## Hướng dẫn build trên Termux (Maven)

```bash
cd SoraNap
mvn clean package
```

File `.jar` hoàn chỉnh sẽ nằm tại `target/SoraNap-1.0.0.jar`. Copy file này vào thư mục `plugins/` của server rồi khởi động lại.
