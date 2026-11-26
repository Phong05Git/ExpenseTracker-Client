# G1 — Hoàn thiện chat persistence
Chỉ thực hiện một mã mỗi lượt. Đọc AGENTS.md và PROGRESS.md; kiểm tra gate trước, build/test phù hợp và ghi bằng chứng. Các bước khảo sát/thiết kế không bắt buộc sửa code; không tạo migration/deploy thật nếu chưa duyệt.

## UI-5.1.6.3 — Repository & Mapper
- Repository: Android
- Điều kiện: G0.04; xác minh tiến độ và phê duyệt nếu cần.
- Mục tiêu và triển khai: Khảo sát pattern repository hiện hữu; tạo contract, mapper và implementation, giữ envelope và pagination.
- Bảo mật: tuân thủ AGENTS.md; dùng fixture giả, không giảm kiểm soát bảo mật. Không tự thay đổi API/schema hoặc cấu hình thật.
- Nghiệm thu: Test mapping null/empty/error và thứ tự, build.
- Xác minh: ghi lệnh build/test hoặc bằng chứng khảo sát/thiết kế phù hợp; ghi kết quả thật, blocker, diff và commit gốc vào PROGRESS.md. Nếu không chạy được, ghi chưa kiểm thử và dừng tại gate.

## UI-5.1.6.4 — Use Cases & DI
- Repository: Android
- Điều kiện: UI-5.1.6.3; xác minh tiến độ và phê duyệt nếu cần.
- Mục tiêu và triển khai: Tạo use case cho bốn thao tác chat và binding Hilt theo convention.
- Bảo mật: tuân thủ AGENTS.md; dùng fixture giả, không giảm kiểm soát bảo mật. Không tự thay đổi API/schema hoặc cấu hình thật.
- Nghiệm thu: Build graph Hilt; test input và chuyển lỗi.
- Xác minh: ghi lệnh build/test hoặc bằng chứng khảo sát/thiết kế phù hợp; ghi kết quả thật, blocker, diff và commit gốc vào PROGRESS.md. Nếu không chạy được, ghi chưa kiểm thử và dừng tại gate.

## UI-5.1.6.5 — ViewModel
- Repository: Android
- Điều kiện: UI-5.1.6.4; xác minh tiến độ và phê duyệt nếu cần.
- Mục tiêu và triển khai: Quản lý phiên, tin nhắn, loading/error, pagination, cancel và race khi đổi phiên/logout.
- Bảo mật: tuân thủ AGENTS.md; dùng fixture giả, không giảm kiểm soát bảo mật. Không tự thay đổi API/schema hoặc cấu hình thật.
- Nghiệm thu: Test state, không rò dữ liệu tài khoản cũ, không gửi trùng.
- Xác minh: ghi lệnh build/test hoặc bằng chứng khảo sát/thiết kế phù hợp; ghi kết quả thật, blocker, diff và commit gốc vào PROGRESS.md. Nếu không chạy được, ghi chưa kiểm thử và dừng tại gate.

## UI-5.1.6.6 — UI Integration
- Repository: Android
- Điều kiện: UI-5.1.6.5; xác minh tiến độ và phê duyệt nếu cần.
- Mục tiêu và triển khai: Kết nối fragment/layout hiện có, tạo/mở phiên, gửi/đọc lịch sử, empty/error.
- Bảo mật: tuân thủ AGENTS.md; dùng fixture giả, không giảm kiểm soát bảo mật. Không tự thay đổi API/schema hoặc cấu hình thật.
- Nghiệm thu: Thiết bị thực hiện đủ luồng, không giả lập assistant.
- Xác minh: ghi lệnh build/test hoặc bằng chứng khảo sát/thiết kế phù hợp; ghi kết quả thật, blocker, diff và commit gốc vào PROGRESS.md. Nếu không chạy được, ghi chưa kiểm thử và dừng tại gate.

## UI-5.1.6.7 — Integration
- Repository: Both
- Điều kiện: UI-5.1.6.6; xác minh tiến độ và phê duyệt nếu cần.
- Mục tiêu và triển khai: Kiểm thử Android–API–DB, restart, nhiều trang, lỗi mạng, refresh JWT, đổi tài khoản.
- Bảo mật: tuân thủ AGENTS.md; dùng fixture giả, không giảm kiểm soát bảo mật. Không tự thay đổi API/schema hoặc cấu hình thật.
- Nghiệm thu: Lịch sử tồn tại sau restart; 401/404 đúng, regression pass.
- Xác minh: ghi lệnh build/test hoặc bằng chứng khảo sát/thiết kế phù hợp; ghi kết quả thật, blocker, diff và commit gốc vào PROGRESS.md. Nếu không chạy được, ghi chưa kiểm thử và dừng tại gate.

## Thứ tự thực hiện phần còn lại của G1

1. **UI-5.1.6.7.7H.3B-FIX (Both).** Hoàn thiện runner thu HTTP receipt và xác nhận ảnh do operator cung cấp. Kiểm thử offline bộ guard, receipt, điều kiện PASS và abort/recovery. Phân biệt xác nhận nội dung UI của operator với HTTP và kiểm tra file tự động. Giữ nguyên Screen Security. Kết quả offline cho phép chuyển sang 8A.
2. **UI-5.1.6.8A (Android).** Bottom Navigation có năm mục theo thứ tự Overview, Transactions, Budgets, Categories và Chat. Bỏ Group Management khỏi điều hướng đang dùng. Đặt FAB Add Transaction ở góc phải phía trên Bottom Navigation, ẩn khi vào Chat. Nghiệm thu trên thiết bị việc chuyển tab, khôi phục tab khi recreate, vị trí và trạng thái FAB, và luồng thêm giao dịch từ các tab còn lại.
3. **UI-5.1.6.8B (Android).** Sau 8A, thiết kế lại Chat theo bố cục hội thoại lấy cảm hứng từ ChatGPT, dùng phong cách ExpenseTracker. Drawer lịch sử bên trái hiển thị danh sách phiên dọc và hỗ trợ tìm kiếm phiên. Tự tải phiên khi cuộn gần cuối danh sách và tải tin cũ khi cuộn gần đầu lịch sử. Bỏ nút Thêm phiên và Thêm tin nhắn khỏi luồng thông thường. Giữ vị trí cuộn khi chèn dữ liệu, chặn request trùng và cho phép phục hồi lỗi tải trang. Tái sử dụng Backend API và lớp nghiệp vụ hiện có khi phù hợp, giữ các cơ chế auth, cách ly phiên và Screen Security. Nghiệm thu trên thiết bị các hành vi trên, cùng tạo, mở, gửi và đọc lịch sử.
4. **Kiểm thử hồi quy (Both).** Sau khi 8B đạt tiêu chí UI, chạy lại auth/session, Chat network, one-shot, pre-send refresh, phân trang, khôi phục và cách ly tài khoản. Kiểm thêm drawer, tìm kiếm, vị trí cuộn, tải trùng, đổi phiên khi đang tải, luồng điều hướng và FAB. Ghi bằng chứng build, JVM và instrumentation tương ứng trước khi đề nghị chạy Live Foundation.
5. **Live Foundation trên giao diện mới (Both).** Sau regression đạt, cập nhật L2 và runbook để kiểm cuộn tự động ở cả hai danh sách thay cho nút tải thêm, đồng bộ runner và pin APK đã kiểm thử. Yêu cầu riêng quyết định dataset, cửa sổ độc quyền, preflight chỉ đọc và phê duyệt live. Thu đủ bằng chứng L1, L2, L3, L8 và L9, gồm UI, HTTP và DB theo từng ca. L4–L7 ngoài phạm vi Foundation và giữ tiêu chí Advanced.
6. **G1 sign-off (Both).** Rà toàn bộ tiêu chí G1, kết quả regression và bằng chứng tích hợp, gồm lịch sử sau restart, 401/404, cùng tiêu chí lỗi mạng, refresh JWT và đổi tài khoản đã nêu ở UI-5.1.6.7. Ghi các kết quả còn thiếu theo từng ca, chuyển trạng thái G1 khi nghiệm thu đầy đủ và có xác nhận.
