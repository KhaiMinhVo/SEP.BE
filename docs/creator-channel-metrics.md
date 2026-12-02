# Tự động cập nhật chỉ số kênh trong Creator Portal

Triển khai backend với migration **V61** và **V62** cùng phiên bản frontend tương ứng trước khi bật đồng bộ. Tạo khóa mã hóa riêng gồm 32 byte, mã hóa Base64 và đặt vào biến `CHANNEL_METRICS_ENCRYPTION_KEY`. Tính năng mặc định tắt cho cả ba nền tảng. Đặt `CHANNEL_METRICS_WORKER_ENABLED=false` để tạm dừng cập nhật nền trong khi Creator vẫn có thể xem số liệu đã lưu.

## Bật đồng bộ theo từng nền tảng

- **Facebook.** Bật `CHANNEL_METRICS_FACEBOOK_ENABLED` khi ứng dụng đã có quyền `pages_show_list` và `pages_read_engagement`. Nếu dùng Facebook Login for Business, đặt `CHANNEL_METRICS_FACEBOOK_CONFIG_ID` thành mã cấu hình đã được duyệt để đọc chỉ số. Chỉ bật `CHANNEL_METRICS_FACEBOOK_INSIGHTS_ENABLED` sau khi xác nhận token của Trang có thể liệt kê video, Reel và đọc Video Insights với quyền `read_insights`, `pages_manage_engagement` và quyền phân tích trên Trang.
- **Instagram.** Bật `CHANNEL_METRICS_INSTAGRAM_ENABLED` với quyền `instagram_business_basic` nếu đăng nhập trực tiếp bằng Instagram hoặc `instagram_basic` nếu đăng nhập qua Meta. Dùng `CHANNEL_METRICS_INSTAGRAM_FACEBOOK_CONFIG_ID` hoặc `CHANNEL_METRICS_INSTAGRAM_UNIFIED_CONFIG_ID` khi cần chọn cấu hình doanh nghiệp đã được duyệt. Bật `CHANNEL_METRICS_INSTAGRAM_INSIGHTS_ENABLED` sau khi xác nhận API trả lượt xem với quyền `instagram_business_manage_insights` cho đăng nhập trực tiếp hoặc `instagram_manage_insights` cho đăng nhập qua Meta.
- **TikTok.** Dùng môi trường Sandbox đã cấu hình và quyền `user.info.stats` để lấy follower. Bật `CHANNEL_METRICS_TIKTOK_ENABLED` sau khi thử bằng ứng dụng và tài khoản thử nghiệm. Bật `CHANNEL_METRICS_TIKTOK_VIDEO_ENABLED` khi quyền `video.list` cho phép lấy lượt xem và Sandbox cấp token có thể làm mới.

## Kiểm tra trên web

1. Mở **Kênh đã liên kết** trong phiên Creator. Dùng Facebook **Amora**, một tài khoản Instagram chuyên nghiệp do nhóm quản lý và TikTok **Khải Minh**. Với kênh đã liên kết từ trước, chọn **Xác minh lại** và cấp quyền cho đúng kênh một lần.
2. Sau khi xác minh, kiểm tra thẻ chuyển từ **Đang cập nhật** sang số Followers và Views TB khi hệ thống lấy được dữ liệu. Đối chiếu hai chỉ số và số video đã đo với dữ liệu trả về từ nền tảng.
3. Đóng trình duyệt và kiểm tra lượt cập nhật kế tiếp sau **24 giờ**. Mở lại trang để đối chiếu số liệu và thời điểm cập nhật.
4. Thử ca chỉ cấp quyền đọc follower. Followers vẫn cập nhật, còn Views TB hiện **Cần cấp quyền**. Dùng một kênh thử riêng để gỡ liên kết trong lúc đang cập nhật, rồi kiểm tra quyền truy cập đã được xóa và lượt đang chạy không ghi thêm số liệu cho kênh đó.

## Cách tính và lưu dữ liệu

**Views TB** là trung bình lượt xem của các nội dung có số liệu hợp lệ trong mẫu tối đa năm video hoặc Reel gần nhất. Giá trị `0` do nền tảng trả về được tính vào mẫu. Định nghĩa lượt xem có thể khác nhau giữa các nền tảng và loại nội dung. Số liệu được lưu riêng với dữ liệu Khám phá Creator và chỉ hiển thị cho chủ kênh.

Quyền truy cập được mã hóa và gắn với kênh đã xác minh cùng chủ sở hữu hiện tại. Backend lưu token mới khi nền tảng cấp lại token, giữ số liệu cũ nếu API gặp lỗi tạm thời và dừng tự cập nhật khi cần cấp lại quyền. API gửi cho trình duyệt số liệu và trạng thái đã xử lý, còn token và thông tin lỗi gốc được giữ ở backend.
