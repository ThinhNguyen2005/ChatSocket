# Báo cáo So sánh 3 Phiên bản Echo Server — Lab 5.3 (Chương 5)

- **Phạm vi giáo trình:** Chương 5 — **Lab 5.3: Kiểm thử tải và tìm nút thắt hiệu năng** (trang 97 & Phụ lục PL.3.5 trang 160)
- **Dữ liệu gốc máy đọc:**
  - Tổng hợp 9 kịch bản (`3 phiên bản × 3 mức tải`): [echo-benchmark-summary.json](benchmarks/echo-benchmark-summary.json)
  - Mẫu log JSONL Server đã che IP (90 dòng tiêu biểu từ mốc 1.000 client của 3 phiên bản): [echo-server-events-masked.jsonl](benchmarks/echo-server-events-masked.jsonl)
- **Mã nguồn liên quan:**
  - 3 phiên bản TCP Echo Server: `src/main/java/com/chat/loadtest/EchoServer.java`
  - Chương trình tạo tải đo RTT (`System.nanoTime()`): `src/main/java/com/chat/loadtest/EchoLoadTestRunner.java`
  - Bộ chạy benchmark tách 2 JVM: `src/main/java/com/chat/loadtest/EchoBenchmarkComparisonRunner.java`
  - Kiểm thử tự động JUnit 5: `src/test/java/com/chat/loadtest/EchoServerComparisonTest.java`

---

## 1. Kiến trúc 3 Phiên bản Echo Server & Kịch bản Đo

### 1.1 Ba phiên bản đối chứng theo đúng Lab 5.3
Cả 3 phiên bản đều sử dụng chung giao thức TCP UTF-8 theo dòng (nhận từng dòng, chuyển in hoa `toUpperCase(Locale.ROOT)` và trả lại client; đóng phiên khi nhận `exit`/`quit` hoặc EOF), cùng cấu hình `backlog = 2048`, `TCP_NODELAY = true`, ghi log sự kiện JSON có cấu trúc qua `StructuredJsonLogger` (đã che IP qua `IpMasker`) và lấy mẫu tài nguyên tiến trình qua `ServerMetricsSampler`:

1. **`SEQUENTIAL` (Tuần tự — Lab 2.1 bản đầu):**
   - Vòng lặp `accept()` gọi thẳng `handleClient(socket)` trên chính luồng nhận kết nối. Server phải phục vụ xong hoàn toàn client hiện tại rồi mới gọi `accept()` nhận client kế tiếp.
2. **`THREAD_PER_CLIENT` (Một luồng mỗi kết nối — Lab 2.1 bản mở rộng, mục 2.5):**
   - Mỗi khi `accept()` nhận 1 kết nối, server tạo 1 **luồng nền tảng (platform OS thread)** riêng (`Thread.ofPlatform().start(...)`) để phục vụ client đó.
3. **`VIRTUAL_THREADS` (Bất đồng bộ / Luồng ảo Java 21+ — Lab 4.1, Mã PL.6):**
   - Mỗi khi `accept()` nhận 1 kết nối, server đẩy tác vụ vào `Executors.newVirtualThreadPerTaskExecutor()`. Khi luồng ảo chờ I/O (`in.readLine()`), JVM tự động giải phóng carrier thread (OS thread) để phục vụ kết nối khác.

### 1.2 Môi trường & Tham số đo tách 2 JVM
- **Hệ điều hành:** Windows 11 (`amd64`, 16 luồng logic CPU)
- **JVM:** Java `23.0.2` (biên dịch target `--release 21`)
- **Cô lập tiến trình:** Mỗi kịch bản khởi chạy 1 tiến trình JVM `EchoServer` độc lập (`-Xmx512m`), chờ `SERVER_READY`, sau đó `EchoLoadTestRunner` chạy từ tiến trình cha để chỉ số CPU, Heap RAM và Peak Platform Threads phản ánh riêng tiến trình server.
- **Các mức tải (`N`):** `100`, `500`, `1.000` client TCP đồng thời.
- **Tham số mỗi client:** `10` thông điệp/client, giãn cách `100 ms`, giữ phiên `holdMs = 2.000 ms`, ramp-up `1.0 ms/client`, `connectTimeout = 3.000 ms`, `readTimeout = 2.000 ms`.

---

## 2. Bảng Số liệu So sánh 3 Phiên bản ở 3 Mức tải

| Phiên bản Echo Server | Mốc Client (`N`) | Thành công / Tổng | Tỷ lệ lỗi Client (%) | Lỗi gói tin (%) | Thông lượng (`msg/s`) | `p50` (ms) | `p95` (ms) | `p99` (ms) | Server CPU Avg / Peak (%) | Server Heap Avg / Peak (MB) | Peak Platform Threads |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **`SEQUENTIAL`** (Tuần tự) | **100** | 2 / 100 | **98.00%** | 98.00% | 6.6 | 0.65 | 7.23 | 7.23 | 4.4% / 6.1% | 5.1 / 7.0 | **11** |
| **`SEQUENTIAL`** (Tuần tự) | **500** | 2 / 500 | **99.60%** | 99.60% | 6.6 | 0.54 | 10.23 | 10.23 | 6.1% / 17.9% | 5.0 / 5.0 | **11** |
| **`SEQUENTIAL`** (Tuần tự) | **1.000** | 2 / 1.000 | **99.80%** | 99.80% | 6.7 | 0.72 | 4.86 | 4.86 | 7.1% / 19.7% | 5.0 / 5.0 | **11** |
| **`THREAD_PER_CLIENT`** (1 luồng/kết nối) | **100** | 100 / 100 | **0.00%** | 0.00% | 472.5 | 0.18 | 9.59 | 27.83 | 13.4% / 19.1% | 11.3 / 12.1 | **111** |
| **`THREAD_PER_CLIENT`** (1 luồng/kết nối) | **500** | 500 / 500 | **0.00%** | 0.00% | 1,949.5 | 0.11 | 260.08 | 404.69 | 37.3% / 49.4% | 24.4 / 34.6 | **511** |
| **`THREAD_PER_CLIENT`** (1 luồng/kết nối) | **1.000** | 1.000 / 1.000 | **0.00%** | 0.00% | 3,272.2 | 0.11 | 20.14 | 82.99 | 41.8% / 60.4% | 34.2 / 45.3 | **1.011** |
| **`VIRTUAL_THREADS`** (Luồng ảo Java 21+) | **100** | 100 / 100 | **0.00%** | 0.00% | 472.3 | 0.68 | 4.94 | 16.06 | 21.3% / 40.3% | 8.3 / 13.0 | **18** |
| **`VIRTUAL_THREADS`** (Luồng ảo Java 21+) | **500** | 500 / 500 | **0.00%** | 0.00% | 1,977.0 | 0.30 | 6.17 | 21.24 | 44.5% / 63.3% | 25.6 / 30.6 | **18** |
| **`VIRTUAL_THREADS`** (Luồng ảo Java 21+) | **1.000** | 1.000 / 1.000 | **0.00%** | 0.00% | **3,301.0** | 0.19 | **11.56** | **66.20** | 43.1% / 57.5% | 41.3 / 51.2 | **18** |

---

## 3. Phân tích Nút thắt Hiệu năng & So sánh Ba Phiên bản

### 3.1 `SEQUENTIAL` — Chặn đầu hàng (Head-of-Line Blocking)
- Vì server xử lý từng kết nối trực tiếp trong vòng lặp `accept()`, trong khi mỗi client giữ phiên `2.000 ms`, nên tại cả 3 mốc tải (`100`, `500`, `1.000`) chỉ đúng **2 client** hoàn thành trước khi các client còn lại bị `READ_TIMEOUT`.
- Tỷ lệ lỗi đạt `98.00%` (100 client) → `99.80%` (1.000 client), thông lượng đứng yên ở mức `~6.6 msg/s`.
- Chỉ dùng `11` platform threads (các luồng nền JVM + 1 luồng accept), hoàn toàn không tận dụng được đa nhân CPU.

### 3.2 `THREAD_PER_CLIENT` — Bùng nổ Luồng Hệ điều hành (OS Thread Explosion)
- Khắc phục được lỗi chặn đầu hàng: phục vụ `100%` kết nối ở cả 3 mốc tải (`0.00%` lỗi), thông lượng tăng lên `3,272.2 msg/s` ở 1.000 client.
- **Nút thắt tài nguyên lộ rõ:** `Peak Platform Threads` tăng tuyến tính đúng 1:1 theo số kết nối (`111` → `511` → **`1.011` OS threads**).
- Do mỗi OS thread có chi phí cấp phát stack ngoài heap (~1 MB/luồng, tức ~1 GB bộ nhớ ảo stack ở 1.000 luồng) và chi phí lập lịch/chuyển ngữ cảnh (context switching) của hệ điều hành, **độ trễ đuôi (`p95`, `p99`) biến động mạnh**: đạt đỉnh `p95 = 260.08 ms`, `p99 = 404.69 ms` ở mốc 500 client và `p99 = 82.99 ms` ở mốc 1.000 client.

### 3.3 `VIRTUAL_THREADS` (Java 21+) — Mở rộng Cao với Số Luồng Nền tảng Cố định
- Phục vụ `100%` kết nối (`0.00%` lỗi) trên cả 3 mốc tải, thông lượng đạt `3,301.0 msg/s` ở 1.000 client.
- **Cải thiện nổi bật nhất:** `Peak Platform Threads` **giữ phẳng ở đúng `18` luồng** xuyên suốt từ `100` → `500` → `1.000` client — **giảm `56.17×` số luồng OS** so với `THREAD_PER_CLIENT` (`1.011` → `18`) tại mốc 1.000 client.
- **Độ trễ đuôi ổn định vượt trội:**
  - Mốc 500 client: `p95` giảm từ `260.08 ms` → **`6.17 ms`** (giảm ~42×), `p99` giảm từ `404.69 ms` → **`21.24 ms`** (giảm ~19×).
  - Mốc 1.000 client: `p95` giảm từ `20.14 ms` → **`11.56 ms`** (giảm ~1.74×), `p99` giảm từ `82.99 ms` → **`66.20 ms`**.
- **Ghi chú về Heap:** Virtual Threads lưu stack continuation gọn nhẹ trên JVM Heap thay vì native OS thread stack, nên `Heap Peak` tăng nhẹ ở mốc 1.000 client (`51.2 MB` so với `45.3 MB`), đổi lại tiết kiệm hàng trăm MB native stack của hệ điều hành và tránh cạn kiệt OS thread khi mở rộng lên hàng nghìn kết nối.

---

## 4. Liên kết với Bước Cải tiến Trước/Sau trên ChatServer
- Kết quả đối chứng **3 phiên bản Echo Server** ở tài liệu này (đáp ứng trọn vẹn gạch đầu dòng 2 của **Lab 5.3** trang 97 & 160) bổ trợ trực tiếp cho báo cáo **Trước/Sau cải tiến trên ChatServer TCP+SSL (100–2.000 client)** tại [LOAD_TEST_BENCHMARK_REPORT.md](LOAD_TEST_BENCHMARK_REPORT.md) (`FixedThreadPool(100)` → `VirtualThreads` + `ReentrantLock` + tách TLS handshake, nâng công suất từ `100` lên `2.000` client, `0.00%` lỗi, `9,354.50 msg/s`).

---

## 5. Cách chạy lại Kiểm thử & Kiểm chứng Che IP
- Chạy bằng script PowerShell:
  ```powershell
  .\run-loadtest.ps1 -Mode echo-benchmark
  ```
- Hoặc chạy trực tiếp lớp `EchoBenchmarkComparisonRunner` sau khi biên dịch (`Java 21+`):
  ```powershell
  mvn test -Dtest=EchoServerComparisonTest
  mvn exec:java "-Dexec.mainClass=com.chat.loadtest.EchoBenchmarkComparisonRunner"
  ```
- Kiểm chứng che IP trên toàn bộ file đầu ra (`echo-benchmark-summary.json` và `echo-server-events-masked.jsonl`): `0` địa chỉ IPv4 thật bị rò rỉ (tất cả đều đã qua `IpMasker` → `127.0.x.x` / `0.0.x.x`).

---

## 6. Nhật ký Sử dụng AI (Theo mẫu Bảng PL.2 — Phụ lục PL.1.4)

| Mục | Nội dung ghi nhận cho Lab 5.3 (3 Phiên bản Echo Server) |
|---|---|
| **Công cụ** | Trợ lý lập trình AI tích hợp trong IDE |
| **Prompt chính** | *"Đối chiếu repo với Giáo trình Lập trình mạng Chương 5 và bổ sung bộ so sánh 3 phiên bản Echo Server (Tuần tự, Một luồng mỗi kết nối, Luồng ảo Java 21+) ở 3 mức tải 100/500/1.000 client."* |
| **Phần được hỗ trợ** | `EchoServer.java`, `EchoLoadTestRunner.java`, `EchoBenchmarkComparisonRunner.java`, `EchoServerComparisonTest.java`, cập nhật `run-loadtest.ps1`, báo cáo `docs/ECHO_SERVER_BENCHMARK_REPORT.md`. |
| **Phần đã sửa (Kiểm chứng phát hiện lỗi)** | Lần chạy benchmark đầu tiên phát hiện `srvCPU`/`srvHeap`/`srvThreadsPeak` bằng `0` do race condition khi tắt tiến trình con (`stdinWatcher` daemon thread gọi `close()` trong lúc `main` thoát trước khi `ServerMetricsSampler.close()` ghi xong file JSON) → đã bổ sung `CountDownLatch closeDone` trong `RunningEchoServer.close()` để đồng bộ hóa việc xả metrics/log trước khi JVM kết thúc, chạy lại xác nhận số liệu `11` vs `111/511/1011` vs `18` platform threads. |
| **Cách kiểm chứng** | - Chạy JUnit 5 `EchoServerComparisonTest` (`3/3` test đạt: UTF-8 tiếng Việt, kiểm chứng chặn tuần tự, tải đồng thời + ngắt đột ngột, kiểm tra regex không rò rỉ IP thật trong JSONL).<br>- Chạy thực tế đủ 9 kịch bản (`3 phiên bản × 100/500/1.000 client`) trong tiến trình JVM tách riêng.<br>- Quét regex xác nhận `0` IP thật trong `docs/benchmarks/echo-benchmark-summary.json` và `docs/benchmarks/echo-server-events-masked.jsonl`. |
