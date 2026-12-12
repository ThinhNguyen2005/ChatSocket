# KAN-214 — Phân tích tám lượt đo TLS

## Nguồn và phương pháp
Ngày đo 07/12/2026 UTC. Nguyễn Thịnh bàn giao dữ liệu của nhánh feat/kan-211-212-loadtest-vthreads tại 590f0aa. Ba tệp trong docs/benchmarks và docs/LOAD_TEST_BENCHMARK_REPORT.md khớp với main d5ee34b. Bảng được trích từ docs/benchmarks/benchmark-summary.json (SHA-256 2f8aabb7e5985559e9dfb65bdf1c537f2a1f16682bdfc7ebd3a62c15cf83600a). Windows 11 amd64, JDK JetBrains 21.0.10, 16 bộ xử lý logic. Mỗi client gửi 10 tin cách nhau 200 ms, giữ phiên 3500 ms. Fixed có 100 worker. Các số liệu dưới đây là kết quả bàn giao, đã kiểm tra đủ tám dòng, tổng client, tỷ lệ lỗi và ACK.

## Kết nối và lưu lượng
| Chế độ | Tải | Kết nối | Hoàn tất | Lỗi | Lỗi % | ACK | Tin/s |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Fixed | 100 | 100 | 100 | 0 | 0.0 | 1000 | 523.41 |
| Fixed | 500 | 100 | 100 | 400 | 80.0 | 1000 | 510.11 |
| Fixed | 1000 | 100 | 100 | 900 | 90.0 | 1000 | 514.2 |
| Fixed | 2000 | 100 | 100 | 1900 | 95.0 | 1000 | 514.74 |
| Virtual | 100 | 100 | 100 | 0 | 0.0 | 1000 | 511.7 |
| Virtual | 500 | 500 | 500 | 0 | 0.0 | 5000 | 2353.94 |
| Virtual | 1000 | 1000 | 1000 | 0 | 0.0 | 10000 | 4820.15 |
| Virtual | 2000 | 2000 | 2000 | 0 | 0.0 | 20000 | 9354.5 |

## Độ trễ và tài nguyên server
| Chế độ | Tải | p50 / p95 / p99 (ms) | CPU TB / đỉnh (%) | Heap TB / đỉnh (MB) | Thread đỉnh | Timeout TLS |
| --- | --- | --- | --- | --- | --- | --- |
| Fixed | 100 | 0.913 / 4.107 / 11.589 | 11.64 / 31.31 | 22.19 / 33.16 | 110 | 0 |
| Fixed | 500 | 0.792 / 1.568 / 2.078 | 9.82 / 38.69 | 30.59 / 70.88 | 110 | 400 |
| Fixed | 1000 | 0.729 / 1.554 / 9.371 | 12.7 / 44.8 | 35.63 / 123.06 | 110 | 900 |
| Fixed | 2000 | 0.751 / 1.347 / 1.74 | 8.86 / 47.38 | 42.14 / 144.51 | 110 | 1900 |
| Virtual | 100 | 2.003 / 10.058 / 15.305 | 10.59 / 40.75 | 20.89 / 24.94 | 30 | 0 |
| Virtual | 500 | 1.601 / 27.322 / 66.286 | 21.22 / 60.3 | 51.95 / 82.89 | 30 | 0 |
| Virtual | 1000 | 3.941 / 40.514 / 59.768 | 27.5 / 60.81 | 96.52 / 139.75 | 30 | 0 |
| Virtual | 2000 | 2.661 / 4.735 / 6.749 | 27.84 / 71.46 | 109.27 / 184.95 | 30 | 0 |

## Diễn giải
Tại 2.000 client, Virtual đạt 18.17 lần thông lượng Fixed. LoadTestRunner chia số ACK cho khoảng từ lần gửi đầu đến ACK cuối. RTT chỉ mô tả các tin đã nhận ACK. Ở mức tải này, p99 của Fixed thấp hơn nhưng 1.900 client Fixed đã lỗi trước khi hoàn thành.

Fixed hoàn tất đúng 100 phiên ở mọi mức. Các lỗi trong JSON đều mang mã HANDSHAKE_TIMEOUT. Mức trần trùng với số worker và phù hợp với hiện tượng phiên giữ worker trong lúc chờ I/O. Chưa có trace để quy nguyên nhân duy nhất cho TLS, CPU hay pinning. JSONL mẫu có 15 CLIENT_ERROR Fixed, chỉ là một phần sự kiện.

Ở 100 client, Fixed đạt 523,41 tin/s và Virtual đạt 511,70. Ở 2.000 client, Virtual có 30 platform thread so với 110, nhưng heap đỉnh cao hơn (184,95 so với 144,51 MB). Do đó dữ liệu bác bỏ cả hai nhận định “luôn nhanh hơn” và “luôn ít RAM hơn”. Mỗi cấu hình chỉ có một lượt trong bộ được cung cấp. Thiếu log đầy đủ, lượt lặp và khoảng tin cậy để khái quát sang máy khác.

## Nhật ký và nghiệm thu
Xem AI_LOG.md. Review trên PR #9 xác nhận danh sách sáu người và sáu cột PL.2. Leader đã công nhận phần benchmark trong [review PR #9](https://github.com/ThinhNguyen2005/ChatSocket/pull/9#pullrequestreview-6275009870). Bảng PL.2 ghi nguồn cho hai thành viên đã có thông tin; bốn nhật ký còn chờ Đức, Nghĩa, Thắng Nguyễn Minh và Văn Tạ Huy Thiên.

## Đối chiếu độc lập trước bàn giao
Đối chiếu ngày 10/12: tất cả ô số của hai bảng (8 dòng kết nối và 8 dòng tài nguyên/độ trễ) khớp trực tiếp benchmark-summary.json. Tỷ lệ 18,17 được tính lại từ 9354,50 / 514,74. Đây là phép đối chiếu tự động do Codex thực hiện. Xác nhận trực tiếp của Anh Phú trong PL.2 áp dụng cho hai client trên cùng một máy.

## Phạm vi theo email bàn giao ngày 07/12/2026
Ba tệp được đối chiếu trên main d5ee34b và branch Leader 590f0aa (ba tệp cũng giữ nguyên ở main cc22e17 sau PR #8): docs/benchmarks/benchmark-summary.json, docs/benchmarks/sample-server-events-masked.jsonl và docs/LOAD_TEST_BENCHMARK_REPORT.md. Không tìm thấy logs/server-fixed-1000.jsonl hoặc logs/server-virtual-2000.jsonl trong hai cây Git hay bộ dự án/QA cục bộ. Không có số đếm độc lập từ hai log đầy đủ. Trong JSONL mẫu, cả 15 CLIENT_ERROR có detail “An established connection was aborted by the software in your host machine”. CONNECT_REFUSED khi thử ramp-up cũ thuộc nhật ký của Leader, không phải số lỗi trong tám dòng JSON cuối.

## Đối chiếu nhận định AI
| Nhận định AI | Số liệu thực tế | Nguồn kiểm chứng | Đúng/Sai/Chưa đủ bằng chứng | Kết luận |
| --- | --- | --- | --- | --- |
| Fixed hoàn tất tối đa 100 client ở bốn tải đã đo. | Lỗi Fixed 0/80/90/95%; Virtual 0/0/0/0%. | JSON: completedClients, clientErrorRatePct | Đúng | Giới hạn quan sát trùng kích thước pool. |
| Ở 2.000 client, Virtual có thông lượng gấp khoảng 18,17 lần Fixed. | 9.354,50 / 514,74 tin/s; ACK 20.000 / 1.000. | JSON: throughputMsgPerSec, totalMessagesAcked | Đúng | Chỉ so sánh lượt đo và cửa sổ ACK đã ghi. |
| Virtual luôn có độ trễ thấp hơn. | Ở 2.000 client, p99 Virtual 6,749 ms; Fixed 1,740 ms. | JSON: p99Ms, completedClients | Sai | RTT chỉ gồm phiên có ACK; hai tập client hoàn thành khác nhau. |
| Virtual luôn tiết kiệm heap hơn. | Heap đỉnh Virtual 184,95 MB; Fixed 144,51 MB ở 2.000 client. | JSON: serverHeapPeakMb | Sai | Virtual phục vụ nhiều phiên hơn và dùng nhiều heap hơn ở tải này. |
| Virtual dùng ít platform thread hơn tại tải lớn nhất. | Đỉnh 30 (Virtual) và 110 (Fixed). | JSON: serverPlatformThreadsPeak | Đúng | Đây là platform threads, chưa đo tổng số virtual thread. |
| Pinning, TLS hoặc CPU riêng lẻ giải thích mọi lỗi. | Ở 2.000 client: Fixed 1.900 HANDSHAKE_TIMEOUT, CPU TB 8,86%; mẫu có 15 CLIENT_ERROR Fixed báo kết nối bị hủy. | JSON: errorBreakdown, serverCpuAvgPct; JSONL: event/detail | Chưa đủ bằng chứng | Mã timeout và thông báo socket mô tả hai góc quan sát; thiếu trace, log đầy đủ và phép thử đối chứng nguyên nhân. |
