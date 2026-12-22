# WF-02 · Xác thực chữ ký bằng email

## Triển khai

- Cấu hình CONTRACT_OTP_HMAC_KEY bằng khóa ngẫu nhiên 32 byte mã hóa Base64, riêng cho từng môi trường. Ví dụ tạo khóa bằng `openssl rand -base64 32`. Cất khóa trong kho bí mật, dùng cùng giá trị trên các instance và không đổi khi có mã đang chờ.
- Kiểm tra EMAIL_VERIFICATION_ENABLED, EMAIL_OTP_SECRET, cấu hình SMTP và địa chỉ gửi. Giữ nguyên ECONTRACT_TEMPLATE_ID và cấu hình khóa API, webhook của eContract.
- Tạm dừng nhận yêu cầu tạo hoặc đồng bộ hợp đồng khi chuyển phiên bản. Chạy Flyway V79 cùng backend mới, thay hết instance cũ rồi cập nhật frontend trước khi mở lại. Instance cũ không thực thi bước OTP. Không chạy backend cũ nếu đã tồn tại lần ký bắt buộc OTP.
- Lần tạo hợp đồng có trước V79 giữ quy trình cũ. Lần tạo mới sau V79 yêu cầu mã từng bên. Hợp đồng ký tay không thay đổi.

## Kiểm tra trên staging

1. Dùng tài khoản Brand và Creator thử nghiệm có email đã xác minh, cùng hợp tác kiểm thử và môi trường ký đã được phép sử dụng. Không dùng hồ sơ thật.
2. Kiểm tra cấu hình gửi theo liên kết và thứ tự ký tuần tự. Kiểm tra nhà cung cấp có tự gửi liên kết hoặc cho phép mở liên kết ngoài hệ thống hay không. OTP của InfluencerMatch không thu hồi chữ ký tại nhà cung cấp.
3. Ký với Brand, trở về InfluencerMatch. Kiểm tra email, nhập sai một lần rồi đóng và mở lại. Creator chưa được cấp liên kết. Gửi lại sau 60 giây, mã cũ phải bị từ chối. Xác nhận mã mới rồi kiểm tra có đúng một thông báo chuyển hợp đồng.
4. Ký với Creator và kiểm tra trạng thái phía Brand. Dù nhà cung cấp báo hoàn tất, hệ thống chỉ cho xem bản gốc và chưa mở bàn giao. Nhập OTP Creator, kiểm tra bản cuối, trạng thái hoàn tất và quyền bàn giao.
5. Khi chưa lấy được PDF hoặc chưa khớp mã kiểm tra tài liệu, mở lại hợp đồng để đồng bộ. Không yêu cầu OTP lần nữa. Kiểm tra một hợp đồng đã hoàn tất trước V79 vẫn tải được.
6. Chỉ ghi nhận trạng thái và thời điểm kiểm thử. Không lưu OTP, liên kết ký, nội dung email hay tài liệu cá nhân vào báo cáo.
