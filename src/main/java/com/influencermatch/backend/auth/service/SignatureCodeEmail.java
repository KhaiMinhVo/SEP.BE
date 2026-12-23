package com.influencermatch.backend.auth.service;

import org.springframework.web.util.HtmlUtils;

final class SignatureCodeEmail {
  private SignatureCodeEmail() {}

  private static String safe(String value) {
    return value == null || value.isBlank() ? "—" : HtmlUtils.htmlEscape(value, "UTF-8");
  }

  static String html(String name, String campaign, String brand, String fee, String code) {
    return """
        <!doctype html>
        <html lang="vi"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Xác thực chữ ký hợp đồng</title></head>
        <body style="margin:0;background:#f5f4fa;color:#172033;font:15px/1.6 Arial,sans-serif">
        <div style="display:none;max-height:0;overflow:hidden;mso-hide:all">Xác nhận chữ ký hợp đồng của bạn trên InfluencerMatch. Mã chỉ có hiệu lực trong 5 phút. Vui lòng kiểm tra thông tin hợp đồng trước khi xác nhận.</div>
        <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:24px 10px">
        <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:600px;table-layout:fixed;background:#fff;border:1px solid #e5def8;border-radius:16px;text-align:left;overflow-wrap:anywhere">
        <tr><td style="padding:22px 24px;border-bottom:1px solid #eee9fb">
        <strong style="font-size:22px;color:#6929dc">InfluencerMatch</strong><br>
        <span style="font-size:13px;color:#546580">Kết nối thương hiệu và nhà sáng tạo</span></td></tr>
        <tr><td style="padding:24px">
        <h1 style="font-size:24px;line-height:1.3;margin:0 0 18px">Xác thực chữ ký hợp đồng</h1>
        Xin chào <strong>%s</strong>,
        <p>Bạn vừa ký hợp đồng hợp tác trên InfluencerMatch. Hãy kiểm tra thông tin và nhập mã dưới đây vào cửa sổ xác thực chữ ký.</p>
        <div style="padding:16px;background:#f7f5ff;border-radius:10px;word-break:break-word">
        Chiến dịch: <strong>%s</strong><br>Thương hiệu: <strong>%s</strong><br>Giá trị hợp đồng: <strong>%s</strong></div>
        <div style="text-align:center;padding:24px 0">
        <strong style="font-size:12px;letter-spacing:1px;color:#53617b">MÃ XÁC THỰC OTP</strong><br>
        <span dir="ltr" style="display:inline-block;margin:10px 0;padding:10px 8px 10px 14px;border:1px solid #d9caff;border-radius:12px;background:#f6f2ff;color:#6226cd;font:bold 36px/1.3 monospace;letter-spacing:6px;white-space:nowrap">%s</span><br>
        Mã có hiệu lực trong <strong>5 phút</strong>.</div>
        <div style="padding:16px;border:1px solid #e5def8;border-radius:10px;font-size:14px">
        <strong>Lưu ý bảo mật</strong><br>Không chia sẻ mã OTP với bất kỳ ai. Nếu bạn không thực hiện thao tác này, hãy liên hệ bộ phận hỗ trợ.</div>
        </td></tr><tr><td style="border-top:1px solid #eee9fb;padding:18px 24px;color:#546580;font-size:13px">
        © InfluencerMatch · Email tự động, vui lòng không trả lời.</td></tr></table></td></tr></table></body></html>
        """.formatted(safe(name), safe(campaign), safe(brand), safe(fee), safe(code));
  }
}
