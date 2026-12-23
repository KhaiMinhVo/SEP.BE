package com.influencermatch.backend.auth.service;

import com.influencermatch.backend.exception.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

@Service
public class SmtpVerificationEmailSender implements VerificationEmailSender {
  private final ObjectProvider<JavaMailSender> sender;
  private final boolean enabled;
  private final String host, from, secret;

  public SmtpVerificationEmailSender(
      ObjectProvider<JavaMailSender> sender,
      @Value("${application.auth.email-verification.enabled:false}") boolean enabled,
      @Value("${spring.mail.host:}") String host,
      @Value("${application.auth.email-verification.from:}") String from,
      @Value("${application.auth.email-verification.secret:}") String secret) {
    this.sender = sender;
    this.enabled = enabled;
    this.host = host;
    this.from = from;
    this.secret = secret;
  }

  @Override
  public void requireConfigured() {
    if (!enabled
        || host.isBlank()
        || from.isBlank()
        || secret.length() < 32
        || sender.getIfAvailable() == null)
      throw new BusinessException(
          ErrorCode.EMAIL_DELIVERY_UNAVAILABLE,
          "Configure SMTP and an OTP secret of at least 32 characters");
  }
  @Override
  public void send(String email, String otp) {
    deliverHtml(email, EmailVerificationTemplate.SUBJECT, EmailVerificationTemplate.text(otp), EmailVerificationTemplate.html(otp));
  }

  @Override
  public void sendSignatureCode(String email, String code, String name, String campaign, String brand, String fee) {
    deliverHtml(email, "[InfluencerMatch] Mã xác thực chữ ký hợp đồng", """
        Xin chào %s,

        Bạn vừa thực hiện ký hợp đồng hợp tác trên InfluencerMatch.
        Chiến dịch: %s
        Thương hiệu: %s
        Giá trị hợp đồng: %s

        Mã xác thực của bạn là %s
        Mã có hiệu lực trong 5 phút. Không chia sẻ mã này cho bất kỳ ai.
        Nếu bạn không thực hiện thao tác trên, hãy liên hệ bộ phận hỗ trợ.
        """.formatted(name, campaign, brand, fee, code), SignatureCodeEmail.html(name, campaign, brand, fee, code));
  }
  @Override
  public void sendContractCode(String email,String code) {
    deliver(email,"InfluencerMatch - Xác thực hợp đồng","Mã OTP của bạn là "+code+". Mã có hiệu lực 5 phút.");
  }
  @Override
  public void sendContractLink(String email,String link) {
    deliver(email,"InfluencerMatch - Lời mời ký hợp đồng","Mở liên kết để xem thông tin và xác thực email: "+link);
  }
  @Override
  public void sendCreatorInvitation(String email, String link) {
    deliverHtml(email, CreatorRegistrationEmail.SUBJECT, CreatorRegistrationEmail.text(link), CreatorRegistrationEmail.html(link));
  }

  @Override
  public void sendCooperationAccountAccess(String email, String link, boolean creatorAccount) {
    deliver(email, "InfluencerMatch - Hướng dẫn tiếp tục lời mời hợp tác",
        creatorAccount
            ? "Email này đã có tài khoản Creator trên InfluencerMatch. Bạn không cần đăng ký lại.\n"
                + "Mở lời mời và đăng nhập bằng tài khoản hiện có:\n" + link
                + "\nNếu quên mật khẩu, chọn Quên mật khẩu tại màn hình đăng nhập."
                + "\nMở liên kết không tự chấp nhận đề xuất hoặc cấp quyền sở hữu kênh."
            : "Email này đã gắn với một tài khoản InfluencerMatch có vai trò khác Creator.\n"
                + "Hệ thống hiện chưa hỗ trợ nhiều vai trò trên cùng tài khoản, nên không tạo thêm tài khoản Creator bằng email này."
                + "\nVui lòng liên hệ influencermatch.sep491@gmail.com hoặc thương hiệu gửi lời mời để được hỗ trợ."
                + "\nKhông gửi mật khẩu, OTP hoặc token cho người khác.");
  }

  @Override
  public void sendCreatorClaimInvitation(String email, String link) {
    deliver(
        email,
        "InfluencerMatch - Thư mời xác nhận quyền sở hữu kênh Creator",
        "Bạn nhận được lời mời xác nhận quyền sở hữu kênh Creator trên InfluencerMatch.\n"
            + link
            + "\n"
            + "Liên kết này có hiệu lực trong vòng 7 ngày kể từ khi được tạo. Việc gửi lại thư mời không gia hạn thời hạn này (Resending does not extend its expiry). Vui lòng đăng nhập bằng tài khoản Creator đã xác thực đúng địa chỉ email này. Nếu bạn chưa có tài khoản, vui lòng liên hệ Admin/Data Manager để nhận thư mời đăng ký. Liên kết này không tự động tạo tài khoản hoặc cấp quyền sở hữu ngay lập tức (does not register an account or grant ownership).");
  }

  @Override
  public void sendCooperationInvitation(String email, String link) {
    deliverHtml(email, CooperationInvitationEmail.SUBJECT, CooperationInvitationEmail.text(link), CooperationInvitationEmail.html(link));
  }

  private void deliverHtml(String email, String subject, String text, String html) {
    deliverHtml(email, subject, text, html, null);
  }

  @Override
  public void sendSignedContract(String email, byte[] pdf) {
    String title = "Hợp đồng hợp tác đã hoàn tất";
    String text = "Cả hai bên đã ký và xác thực OTP thành công. Bản PDF đã ký được đính kèm email này.";
    deliverHtml(email, "[InfluencerMatch] " + title, text, """
        <div style="background:#f5f3ff;padding:24px;font:15px/1.6 Arial,sans-serif;color:#20203d">
          <div style="max-width:540px;margin:auto;background:white;padding:28px;border-radius:16px">
            <strong style="color:#6929db;font-size:22px">InfluencerMatch</strong>
            <h2>%s</h2><p>%s</p>
            <p style="background:#e7faf3;color:#08664c;padding:14px;border-radius:10px">✓ Đã xác thực cả hai chữ ký</p>
            <p>Vui lòng lưu tài liệu ở nơi an toàn và chỉ chia sẻ với người có quyền truy cập.</p>
          </div>
        </div>
        """.formatted(title,text),pdf);
  }

  private void deliverHtml(String email, String subject, String text, String html, byte[] pdf) {
    requireConfigured();
    try {
      var message = sender.getObject().createMimeMessage();
      var helper = new MimeMessageHelper(message, true, "UTF-8");
      helper.setFrom(from, "InfluencerMatch");
      helper.setTo(email);
      helper.setReplyTo(CooperationInvitationEmail.SUPPORT);
      helper.setSubject(subject);
      helper.setText(text, html);
      if (pdf != null) helper.addAttachment("hop-dong-da-ky.pdf",
          new org.springframework.core.io.ByteArrayResource(pdf), "application/pdf");
      sender.getObject().send(message);
    } catch (MailException | jakarta.mail.MessagingException | java.io.UnsupportedEncodingException ex) {
      throw new BusinessException(ErrorCode.EMAIL_DELIVERY_UNAVAILABLE, "Unable to send email. Please try again.");
    }
  }

  @Override
  public void sendPasswordSetup(String email, String otp) {
    deliver(
        email,
        "InfluencerMatch - Thiết lập mật khẩu tài khoản của bạn",
        "Mã thiết lập mật khẩu của bạn là: "
            + otp
            + "\nMã này có hiệu lực trong vòng 10 phút. Tuyệt đối không chia sẻ mã này với bất kỳ ai.");
  }

  @Override
  public void sendPasswordReset(String email, String otp) {
    deliver(
        email,
        "InfluencerMatch - Đặt lại mật khẩu",
        "Mã đặt lại mật khẩu của bạn là: " + otp
            + "\nMã có hiệu lực trong 10 phút. Không chia sẻ mã này với người khác."
            + "\nNếu bạn không yêu cầu đặt lại mật khẩu, hãy bỏ qua email này.");
  }

  private void deliver(String email, String subject, String text) {
    requireConfigured();
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(email);
    message.setSubject(subject);
    message.setText(text);
    try {
      sender.getObject().send(message);
    } catch (MailException ex) {
      throw new BusinessException(
          ErrorCode.EMAIL_DELIVERY_UNAVAILABLE, "Unable to send email. Please try again.");
    }
  }
}
