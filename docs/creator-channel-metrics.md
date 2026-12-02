# Tự động cập nhật chỉ số kênh trong Creator Portal

Triển khai crawler trước, sau đó backend với migration **V65** và frontend. Backend và crawler dùng chung service key như luồng Discovery Refresh. Backend gửi khóa qua `X-Service-Key` khi gọi `POST /test-scrape` với `expected_external_id`. Đặt `CHANNEL_METRICS_ENCRYPTION_KEY` thành khóa Base64 32 byte để lưu quyền đọc Followers của Meta. Đặt `CHANNEL_METRICS_WORKER_ENABLED=false` để tạm dừng cập nhật nền. Có thể đặt `CHANNEL_METRICS_CRAWLER_ENABLED=false` để quay về cơ chế đồng bộ bằng API nền tảng trong thời gian xử lý sự cố triển khai.

## Bật đồng bộ theo từng nền tảng

- **Facebook.** Bật `CHANNEL_METRICS_FACEBOOK_ENABLED=true`. Followers giữ nguồn API nền tảng và cần `pages_show_list`, `pages_read_engagement`. Views TB lấy từ video hoặc Reel công khai crawler đo được.
- **Instagram.** Bật `CHANNEL_METRICS_INSTAGRAM_ENABLED=true`. Quyền `instagram_business_basic` khi đăng nhập trực tiếp hoặc `instagram_basic` khi đăng nhập qua Meta dùng để lấy Followers. Views TB lấy từ crawler.
- **TikTok.** Bật `CHANNEL_METRICS_TIKTOK_ENABLED=true` sau khi xác nhận OAuth Sandbox và chức năng đối chiếu Author ID hoạt động. Crawler lấy cả Followers và Views TB. Luồng xác minh dùng bộ quyền TikTok mặc định.

## Kiểm tra trên web

1. Mở **Kênh đã liên kết** trong phiên Creator. Dùng Facebook **Amora**, một tài khoản Instagram chuyên nghiệp do nhóm quản lý và TikTok **Khải Minh**. Với kênh đã liên kết từ trước, chọn **Xác minh lại** và cấp quyền cho đúng kênh một lần.
2. Sau khi xác minh, kiểm tra thẻ chuyển từ **Đang cập nhật** sang số Followers và Views TB khi hệ thống lấy được dữ liệu. Đối chiếu hai chỉ số và số video đã đo với dữ liệu trả về từ nền tảng.
3. Đóng trình duyệt và kiểm tra lượt cập nhật kế tiếp sau **24 giờ**. Mở lại trang để đối chiếu số liệu và thời điểm cập nhật.
4. Đối chiếu nguồn trên từng chỉ số. Với Facebook hoặc Instagram bị thu hồi quyền đọc Followers, crawler vẫn cập nhật Views TB. Dùng một kênh thử riêng để kiểm tra gỡ liên kết trong lúc crawl. Kết quả đang chạy phải bị loại khi liên kết không còn hiệu lực.

## Cách tính và lưu dữ liệu

**Views TB** là trung bình lượt xem của các nội dung có số liệu hợp lệ trong mẫu tối đa năm video hoặc Reel gần nhất. Giá trị `0` do nền tảng trả về được tính vào mẫu. Định nghĩa lượt xem có thể khác nhau giữa các nền tảng và loại nội dung. Số liệu được lưu riêng với dữ liệu Khám phá Creator và chỉ hiển thị cho chủ kênh.

Nếu crawler không đo được lượt xem hợp lệ, trường Views TB hiển thị **Chưa có dữ liệu**. Worker giữ số và nguồn hợp lệ đã lưu khi lần thử sau gặp lỗi. Quyền đọc Followers được mã hóa và gắn với phiên xác minh cùng chủ sở hữu. Kết quả crawler phải khớp ID chính thức của kênh trước khi lưu.
