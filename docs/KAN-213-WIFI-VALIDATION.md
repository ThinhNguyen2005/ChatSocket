# KAN-213 — Kiểm chứng multicast trên card Wi-Fi

## Minh chứng Wi-Fi ngày 10/12/2026

Wireshark/TShark 4.6.10, capture trên Wi-Fi vật lý tại máy phát. Một client JavaFX đăng nhập để tham gia nhóm. Hai tiến trình ServerMain kế tiếp dùng khóa ký hiện có, nhận thông báo qua stdin và phát với CHAT_ADMIN_MULTICAST_TTL lần lượt là 1 và 4. Tùy chọn JVM -Djava.net.preferIPv4Stack=true khắc phục lỗi khởi động Invalid argument: setsockopt quan sát được ở cấu hình mặc định. CHAT_LAN_IP được đặt cho riêng từng tiến trình. Mỗi PCAPNG bàn giao chứa một gói thật được lọc từ phiên bắt, giữ thời điểm và dữ liệu gói.

| STT | Kết quả | PCAPNG | SHA-256 |
| --- | --- | --- | --- |
| 7 | IGMPv3 Membership Report 0x22, Change To Exclude Mode, nhóm 230.0.0.1 | 07-igmp-capture.pcapng | ad37e642b1831f89bfefa15e5a13ae28673acc3cd79fff53dbf43927c4271ad4 |
| 8 | Admin CSA2, UDP 9997, IPv4 TTL = 1 | 08-multicast-ttl-1.pcapng | 3292ca52a0f791762e6cce8b18d1d34656a0f48cdc1c94e66d84d3bb25782759 |
| 9 | Admin CSA2, UDP 9997, IPv4 TTL = 4 | 09-multicast-ttl-4.pcapng | 5adce2be02f5c0f32744aba0bdf615e1eb43e40e029f7c6881645867fa2f1266 |

Trạng thái theo chín nhóm minh chứng: 02–09 PASS. Nhóm 01 BLOCKED: có ba client JavaFX trên một máy, chưa có máy vật lý thứ hai. Các ảnh, PCAPNG và log chi tiết lưu tại bộ bàn giao QA cục bộ. Mốc Maven trên nhánh: 46/46 PASS trong clean verify.

## Đối chiếu ảnh với packet details
Đọc từng PCAPNG với bộ lọc hiển thị `igmp || udp.port == 9997`. NetworkConstants.MULTICAST_PORT = 9997. Frame number thuộc từng PCAPNG đã lọc. ServerMain mặc định TTL 1 khi CHAT_ADMIN_MULTICAST_TTL trống. Đã kiểm tra biến không đặt ở scope Process, User và Machine sau phiên capture.

- 07: Gói 1 • IGMPv3 Membership Report (0x22), TTL 1. Đích IPv4 224.0.0.22; Group Record 230.0.0.1, Change To Exclude Mode. Máy thử báo tham gia nhóm Admin trên Wi-Fi. PASS.
- 08: Gói 1 • IPv4/UDP, đích 230.0.0.1:9997, TTL 1. Header của gói Admin tại máy phát khớp cấu hình TTL 1. PASS.
- 09: Gói 1 • IPv4/UDP, đích 230.0.0.1:9997, TTL 4. Header tại máy phát phản ánh cấu hình TTL 4 sau khi khởi động lại server. PASS.

Hai client thật trên cùng máy đã gửi và nhận hai chiều trong #general qua địa chỉ Wi-Fi của server. Thử nghiệm này bổ sung cho DEMO-02; DEMO-01 vẫn chờ máy vật lý thứ hai.

## Đối chiếu trước nghiệm thu LAN

Hai ảnh bổ sung của User627 và User809 ghi cùng một cuộc trao đổi trong #general qua địa chỉ Wi-Fi. Đối chiếu tệp gốc trong gói bàn giao KAN-213/logs/live-daa16cab/ bằng SHA-256.

| Ảnh tại máy thử | SHA-256 |
| --- | --- |
| exchange-11224.png | a1121930be6243f491c6484d765f8b97121d76ee97affe1aaf910eaa8fdf2952 |
| exchange-13296.png | 58dc3e58c5b87025b8069a076ccaddacb6ca79d8f573a6bdeea92b3609e7afdd |

Ba PCAPNG đã được đọc lại bằng TShark với bộ lọc `igmp || udp.port == 9997`. Từng file cho đúng frame số 1 và các trường trong bảng trên.
