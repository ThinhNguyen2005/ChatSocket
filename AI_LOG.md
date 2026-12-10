# KAN-214 — Nhật ký sử dụng AI (bản đối chiếu một phần)

## Nguyễn Thịnh
Nguồn: nội dung email của Nguyễn Thịnh lúc 12:43 ngày 07/12/2026 do Anh Phú cung cấp trong yêu cầu, đối chiếu mục 5 của docs/LOAD_TEST_BENCHMARK_REPORT.md. Toàn bộ thao tác sửa và kết quả kiểm chứng trong bảng này do Nguyễn Thịnh báo cáo. Phạm vi đối chiếu độc lập của Codex gồm JSON tổng hợp và JSONL mẫu. Hai log đầy đủ chưa được cung cấp.

| Mục | Nội dung ghi nhận cho `KAN-211` & `KAN-212` |
|---|---|
| **Công cụ** | Trợ lý lập trình AI tích hợp trong IDE (kết hợp tra cứu Context7 MCP: `/websites/openjdk`, `/openjdk/jdk`, `/google/gson`) |
| **Prompt chính** | *"Tìm nguyên nhân Virtual Threads bị pinning với `synchronized` trong OpenJDK JEP 444/491, cách đo CPU/Heap/Threads bằng MXBean, và kiểm chứng Gson serialize số thực hữu hạn cho công cụ kiểm thử tải 100–2.000 client."* |
| **Phần được hỗ trợ** | `ServerConfig.java`, `IpMasker.java`, `StructuredJsonLogger.java`, `ServerMetricsSampler.java`, `LatencyStats.java`, `LoadTestRunner.java`, `BenchmarkComparisonRunner.java`, tối ưu `ServerMain.java`/`ServerHandler.java`/`ServerManager.java`. |
| **Phần đã sửa (Kiểm chứng phát hiện lỗi)** | 1) Regex IPv4 dùng `\b` ban đầu bỏ sót chuỗi có dấu `_` như `msg_from_192.168.1.99` -> unit test `StructuredJsonLoggerTest` bắt được và đã sửa sang lookaround `(?<!\d)...(?!\d)`.<br>2) Regex IPv6 ban đầu khớp nhầm chuỗi giờ `04:59:21` trong timestamp ISO -> đã sửa chỉ khớp địa chỉ IPv6 thật (`::` hoặc 8 hextet) và bổ sung test bảo vệ timestamp trong `IpMaskerTest`.<br>3) Chạy `BenchmarkComparisonRunner` qua `mvn exec:java` ban đầu không tìm thấy `ServerMain` vì `java.class.path` chỉ chứa `plexus-classworlds` -> sửa `resolveClasspath()` lấy URL từ `URLClassLoader`.<br>4) Phát tải quá gắt trong 300ms gây tràn `SOMAXCONN=200` của Windows 11 (`CONNECT_REFUSED` 58.5%–83.2%) -> chuyển sang ramp-up 2 pha `1.5 ms/client` + ưu tiên `acceptThread` `MAX_PRIORITY`. |
| **Cách kiểm chứng** | - Chạy toàn bộ bộ JUnit 5 tests (`mvn clean test`) gồm unit tests + integration test SSL/TLS.<br>- Chạy thực tế đủ 8 lượt đo đối chứng (`100`/`500`/`1.000`/`2.000` client × `FIXED`/`VIRTUAL`), kết quả `VirtualThreads` đạt `2.000/2.000` (`0.00%` lỗi, `9,354.50 msg/s`).<br>- Quét regex `Select-String` xác nhận `0` rò rỉ IP thật trong `docs/benchmarks/*` và `logs/*`. |

## Huỳnh Anh Phú — phiên làm việc ChatSocket

| Mục PL.2 | Nội dung và người thực hiện |
| --- | --- |
| Công cụ | Anh Phú giao việc cho Codex trong workspace Windows; Codex dùng PowerShell 5.1, Maven, Git, GitHub API và Wireshark/TShark. |
| Prompt chính | Anh Phú yêu cầu “Kiểm chứng từng con số với JSON nguồn”, yêu cầu giữ commit BOM và dùng Wi-Fi đang kết nối để thử multicast. Trong phiên nghiệm thu, Anh Phú yêu cầu mở hai client trên máy của mình. |
| Phần AI đề xuất | Phân biệt lỗi discovery của JUnit với lỗi dọn tệp protobuf khi clean build. Đối chiếu hành vi trước/sau thay đổi plugin; tách RTT của các tin có ACK khỏi tỷ lệ client thất bại. |
| Phần thực hiện và sửa | Codex đặt đường dẫn JDK 21/Maven 3.9.16 cho tiến trình, đối chiếu BOM và kiểm tra parser PowerShell 5.1, giữ commit f1932c0. Codex tái hiện lỗi clean build, thử tách thư mục tạm (vẫn lỗi), rồi cập nhật plexus-utils của plugin. Anh Phú cung cấp cấu hình, chỉ dẫn và quyền dùng Wi-Fi. Ai cài công cụ, tạo khóa hay thực hiện từng thao tác thủ công trước phiên này chưa được xác nhận. |
| Phương pháp và kết quả kiểm chứng | Codex chạy Maven ở fork mặc định (46/46, gồm kiểm thử TLS và Admin multicast), kiểm tra log TLS, chạy client JavaFX, chat nhóm và riêng, /join, LEFT, multicast UTF-8 với cặp khóa Ed25519 hiện có, đọc ba PCAPNG thật. Codex kiểm tra commit, diff, PR và CI; đối chiếu tám dòng JSON với bảng phân tích. Hai ảnh bổ sung ghi nhận trao đổi qua địa chỉ Wi-Fi trên một máy. **Anh Phú trực tiếp kiểm tra/chỉnh sửa**: PENDING — cần chính Anh Phú ghi thao tác, kết quả và minh chứng đã tự xem. |

## Thành viên còn thiếu
Tài liệu bàn giao nêu Đức (KAN-207/208) và Nghĩa (KAN-209/210). Chờ xác nhận họ tên, phân công và nhật ký gốc. Chưa đối chiếu danh sách nhóm với PL.2 gốc. Mỗi thành viên tự bổ sung một hàng bên dưới.

| Thành viên | Công cụ | Prompt chính | Phần AI hỗ trợ | Phần tự sửa | Cách kiểm chứng |
| --- | --- | --- | --- | --- | --- |
| Đức | PENDING | PENDING | PENDING | PENDING | PENDING |
| Nghĩa | PENDING | PENDING | PENDING | PENDING | PENDING |

Yêu cầu thu thập đã gửi tại PR #9, bình luận 7577335903. Tại thời điểm đối chiếu chưa có trả lời của thành viên. Chờ danh sách chính thức và bản PL.2 để kiểm tra còn thành viên nào khác.
