# KAN-214 — Nhật ký sử dụng AI (bản đối chiếu một phần)

## Nguyễn Thịnh
Trích nhật ký đã ghi tại docs/LOAD_TEST_BENCHMARK_REPORT.md, mục 5.

| Mục | Nội dung ghi nhận cho `KAN-211` & `KAN-212` |
|---|---|
| **Công cụ** | Trợ lý lập trình AI tích hợp trong IDE (kết hợp tra cứu Context7 MCP: `/websites/openjdk`, `/openjdk/jdk`, `/google/gson`) |
| **Prompt chính** | *"Tìm nguyên nhân Virtual Threads bị pinning với `synchronized` trong OpenJDK JEP 444/491, cách đo CPU/Heap/Threads bằng MXBean, và kiểm chứng Gson serialize số thực hữu hạn cho công cụ kiểm thử tải 100–2.000 client."* |
| **Phần được hỗ trợ** | `ServerConfig.java`, `IpMasker.java`, `StructuredJsonLogger.java`, `ServerMetricsSampler.java`, `LatencyStats.java`, `LoadTestRunner.java`, `BenchmarkComparisonRunner.java`, tối ưu `ServerMain.java`/`ServerHandler.java`/`ServerManager.java`. |
| **Phần đã sửa (Kiểm chứng phát hiện lỗi)** | 1) Regex IPv4 dùng `\b` ban đầu bỏ sót chuỗi có dấu `_` như `msg_from_192.168.1.99` -> unit test `StructuredJsonLoggerTest` bắt được và đã sửa sang lookaround `(?<!\d)...(?!\d)`.<br>2) Regex IPv6 ban đầu khớp nhầm chuỗi giờ `04:59:21` trong timestamp ISO -> đã sửa chỉ khớp địa chỉ IPv6 thật (`::` hoặc 8 hextet) và bổ sung test bảo vệ timestamp trong `IpMaskerTest`.<br>3) Chạy `BenchmarkComparisonRunner` qua `mvn exec:java` ban đầu không tìm thấy `ServerMain` vì `java.class.path` chỉ chứa `plexus-classworlds` -> sửa `resolveClasspath()` lấy URL từ `URLClassLoader`.<br>4) Phát tải quá gắt trong 300ms gây tràn `SOMAXCONN=200` của Windows 11 (`CONNECT_REFUSED` 58.5%–83.2%) -> chuyển sang ramp-up 2 pha `1.5 ms/client` + ưu tiên `acceptThread` `MAX_PRIORITY`. |
| **Cách kiểm chứng** | - Chạy toàn bộ bộ JUnit 5 tests (`mvn clean test`) gồm unit tests + integration test SSL/TLS.<br>- Chạy thực tế đủ 8 lượt đo đối chứng (`100`/`500`/`1.000`/`2.000` client × `FIXED`/`VIRTUAL`), kết quả `VirtualThreads` đạt `2.000/2.000` (`0.00%` lỗi, `9,354.50 msg/s`).<br>- Quét regex `Select-String` xác nhận `0` rò rỉ IP thật trong `docs/benchmarks/*` và `logs/*`. |

## Huỳnh Anh Phú — phiên ngày 10/12/2026
Công cụ: Codex. Yêu cầu chính từ chỉ dẫn của Anh Phú: “Kiểm chứng từng con số với JSON nguồn.” AI đã đọc JSON/JSONL, đối chiếu tám cấu hình, tính tỷ lệ throughput và kiểm tra các diễn giải về heap, lỗi, latency. Kiểm chứng tự động bằng tổng hoàn tất + lỗi, tỷ lệ client lỗi, số ACK và tổng lỗi theo mã. Phần Anh Phú trực tiếp kiểm tra/chỉnh sửa: PENDING xác nhận của Anh Phú. Chưa nhận bản nhật ký cũ để đối chiếu.

## Thành viên còn thiếu
Tài liệu bàn giao nêu Đức (KAN-207/208) và Nghĩa (KAN-209/210). Chờ xác nhận họ tên, phân công và nhật ký gốc. Chưa đối chiếu danh sách nhóm với PL.2 gốc. Mỗi thành viên tự bổ sung một hàng bên dưới.

| Thành viên | Công cụ | Prompt chính | Phần AI hỗ trợ | Phần tự sửa | Cách kiểm chứng |
| --- | --- | --- | --- | --- | --- |
| Đức | PENDING | PENDING | PENDING | PENDING | PENDING |
| Nghĩa | PENDING | PENDING | PENDING | PENDING | PENDING |
