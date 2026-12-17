package com.influencermatch.backend.contract;

import com.influencermatch.backend.cooperation.CollaborationVideoStorage;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public final class ContractStorageService {
  private static final int MAX_BYTES = 15 * 1024 * 1024;
  private final CollaborationVideoStorage storage;
  public ContractStorageService(CollaborationVideoStorage storage) { this.storage = storage; }

  public record StoredPdf(UUID key, String sha256) {}

  public record CertificateDeliverable(String title, String dueAt, String status) {}

  public record CertificateData(
      String collaborationCode,
      String campaignName,
      String brandName,
      String creatorName,
      String channelsText,
      String agreedFeeText,
      String contractSummary,
      String completedAt,
      List<CertificateDeliverable> deliverables,
      String acceptedAt,
      String acceptedBy,
      String metricSourceLabel
  ) {}

  public byte[] renderAcceptanceCertificate(CertificateData data) throws IOException {
    byte[] fontBytes = new ClassPathResource("fonts/NotoSans-Regular.ttf").getContentAsByteArray();
    BaseFont base = BaseFont.createFont("NotoSans-Regular.ttf", BaseFont.IDENTITY_H,
        BaseFont.EMBEDDED, false, fontBytes, null);

    Color brandPurple = new Color(109, 40, 217);
    Color inkDark = new Color(15, 23, 42);
    Color inkMuted = new Color(100, 116, 139);
    Color bgSoft = new Color(248, 250, 252);
    Color bgPurpleSoft = new Color(245, 243, 255);
    Color borderLight = new Color(226, 232, 240);
    Color greenText = new Color(5, 150, 105);

    Font fMottoBold = new Font(base, 10, Font.BOLD, inkDark);
    Font fMottoSub = new Font(base, 9.5f, Font.NORMAL, inkMuted);
    Font fTitle = new Font(base, 16, Font.BOLD, brandPurple);
    Font fSubCode = new Font(base, 9.5f, Font.NORMAL, inkMuted);
    Font fSection = new Font(base, 11, Font.BOLD, brandPurple);
    Font fLabel = new Font(base, 9.5f, Font.BOLD, inkMuted);
    Font fVal = new Font(base, 10, Font.NORMAL, inkDark);
    Font fValBold = new Font(base, 10, Font.BOLD, inkDark);
    Font fTh = new Font(base, 9.5f, Font.BOLD, Color.WHITE);
    Font fStatus = new Font(base, 9.5f, Font.BOLD, greenText);
    Font fFoot = new Font(base, 8.5f, Font.ITALIC, inkMuted);

    var out = new ByteArrayOutputStream();
    var document = new Document(PageSize.A4, 42, 42, 38, 38);
    PdfWriter.getInstance(document, out);
    document.open();
    try {
      Paragraph motto = new Paragraph("CỘNG HÒA XÃ HỘI CHỦ NGHĨA VIỆT NAM", fMottoBold);
      motto.setAlignment(Element.ALIGN_CENTER);
      document.add(motto);

      Paragraph mottoSub = new Paragraph("Độc lập - Tự do - Hạnh phúc", fMottoSub);
      mottoSub.setAlignment(Element.ALIGN_CENTER);
      mottoSub.setSpacingAfter(12);
      document.add(mottoSub);

      Paragraph title = new Paragraph("BIÊN BẢN NGHIỆM THU HỢP TÁC", fTitle);
      title.setAlignment(Element.ALIGN_CENTER);
      title.setSpacingAfter(3);
      document.add(title);

      Paragraph ref = new Paragraph("Mã hợp tác: " + data.collaborationCode(), fSubCode);
      ref.setAlignment(Element.ALIGN_CENTER);
      ref.setSpacingAfter(14);
      document.add(ref);

      PdfPTable divider = new PdfPTable(1);
      divider.setWidthPercentage(100);
      PdfPCell divCell = new PdfPCell(new Phrase(""));
      divCell.setBorder(Rectangle.TOP);
      divCell.setBorderColorTop(brandPurple);
      divCell.setBorderWidthTop(1.5f);
      divCell.setFixedHeight(8);
      divider.addCell(divCell);
      document.add(divider);

      Paragraph sec1 = new Paragraph("I. THÔNG TIN HỢP TÁC", fSection);
      sec1.setSpacingBefore(4);
      sec1.setSpacingAfter(6);
      document.add(sec1);

      PdfPTable infoTable = new PdfPTable(new float[]{32f, 68f});
      infoTable.setWidthPercentage(100);
      addInfoRow(infoTable, "Chiến dịch", data.campaignName(), fLabel, fValBold, bgSoft, borderLight);
      addInfoRow(infoTable, "Thương hiệu (Bên A)", data.brandName(), fLabel, fVal, bgSoft, borderLight);
      addInfoRow(infoTable, "Nhà sáng tạo (Bên B)", data.creatorName(), fLabel, fVal, bgSoft, borderLight);
      addInfoRow(infoTable, "Kênh thực hiện", data.channelsText(), fLabel, fVal, bgSoft, borderLight);
      addInfoRow(infoTable, "Thù lao đã chốt", data.agreedFeeText(), fLabel, fValBold, bgSoft, borderLight);
      addInfoRow(infoTable, "Chứng từ hợp đồng", data.contractSummary(), fLabel, fVal, bgSoft, borderLight);
      addInfoRow(infoTable, "Thời điểm hoàn tất", data.completedAt(), fLabel, fVal, bgSoft, borderLight);
      document.add(infoTable);

      Paragraph sec2 = new Paragraph("II. HẠNG MỤC BÀN GIAO ĐÃ NGHIỆM THU", fSection);
      sec2.setSpacingBefore(14);
      sec2.setSpacingAfter(6);
      document.add(sec2);

      PdfPTable delTable = new PdfPTable(new float[]{8f, 44f, 26f, 22f});
      delTable.setWidthPercentage(100);
      for (String h : List.of("STT", "Hạng mục ấn phẩm", "Hạn bàn giao", "Trạng thái")) {
        PdfPCell hc = new PdfPCell(new Phrase(h, fTh));
        hc.setBackgroundColor(brandPurple);
        hc.setBorderColor(brandPurple);
        hc.setPadding(7);
        delTable.addCell(hc);
      }
      int idx = 1;
      for (CertificateDeliverable item : data.deliverables()) {
        Color rowBg = (idx % 2 == 0) ? bgSoft : Color.WHITE;
        addCell(delTable, String.valueOf(idx++), fVal, rowBg, borderLight, Element.ALIGN_CENTER);
        addCell(delTable, item.title(), fValBold, rowBg, borderLight, Element.ALIGN_LEFT);
        addCell(delTable, item.dueAt(), fVal, rowBg, borderLight, Element.ALIGN_LEFT);
        addCell(delTable, item.status(), fStatus, rowBg, borderLight, Element.ALIGN_LEFT);
      }
      document.add(delTable);

      Paragraph sec3 = new Paragraph("III. XÁC NHẬN NGHIỆM THU", fSection);
      sec3.setSpacingBefore(14);
      sec3.setSpacingAfter(6);
      document.add(sec3);

      PdfPTable accTable = new PdfPTable(new float[]{32f, 68f});
      accTable.setWidthPercentage(100);
      addInfoRow(accTable, "Thời điểm nghiệm thu", data.acceptedAt(), fLabel, fVal, bgPurpleSoft, borderLight);
      addInfoRow(accTable, "Đại diện nghiệm thu", data.acceptedBy(), fLabel, fVal, bgPurpleSoft, borderLight);
      addInfoRow(accTable, "Nguồn số liệu đối soát", data.metricSourceLabel(), fLabel, fVal, bgPurpleSoft, borderLight);
      document.add(accTable);

      PdfPTable signTable = new PdfPTable(new float[]{50f, 50f});
      signTable.setWidthPercentage(100);
      signTable.setSpacingBefore(18);
      for (String side : List.of("ĐẠI DIỆN BÊN A (THƯƠNG HIỆU)\n" + data.brandName() + "\n\nĐã xác nhận nghiệm thu trên hệ thống",
          "ĐẠI DIỆN BÊN B (NHÀ SÁNG TẠO)\n" + data.creatorName() + "\n\nĐã hoàn thành bàn giao theo hợp đồng")) {
        PdfPCell sc = new PdfPCell(new Phrase(side, fVal));
        sc.setBorderColor(borderLight);
        sc.setBackgroundColor(bgSoft);
        sc.setPadding(12);
        sc.setHorizontalAlignment(Element.ALIGN_CENTER);
        signTable.addCell(sc);
      }
      document.add(signTable);

      Paragraph footer = new Paragraph("Biên bản được khởi tạo tự động từ nền tảng InfluencerMatch và lưu trữ toàn vẹn bằng mã băm SHA-256.", fFoot);
      footer.setAlignment(Element.ALIGN_CENTER);
      footer.setSpacingBefore(14);
      document.add(footer);
    } finally {
      document.close();
    }
    return out.toByteArray();
  }

  private static void addInfoRow(
      PdfPTable table, String label, String value, Font fLabel, Font fVal, Color labelBg, Color borderColor) {
    PdfPCell c1 = new PdfPCell(new Phrase(label, fLabel));
    c1.setBackgroundColor(labelBg);
    c1.setBorderColor(borderColor);
    c1.setPadding(7);
    table.addCell(c1);

    PdfPCell c2 = new PdfPCell(new Phrase(value == null || value.isBlank() ? "—" : value, fVal));
    c2.setBackgroundColor(Color.WHITE);
    c2.setBorderColor(borderColor);
    c2.setPadding(7);
    table.addCell(c2);
  }

  private static void addCell(PdfPTable table, String text, Font font, Color bg, Color borderColor, int align) {
    PdfPCell cell = new PdfPCell(new Phrase(text == null || text.isBlank() ? "—" : text, font));
    cell.setBackgroundColor(bg);
    cell.setBorderColor(borderColor);
    cell.setPadding(7);
    cell.setHorizontalAlignment(align);
    table.addCell(cell);
  }

  public byte[] render(String title, List<String> paragraphs) throws IOException {
    byte[] fontBytes = new ClassPathResource("fonts/NotoSans-Regular.ttf").getContentAsByteArray();
    BaseFont font = BaseFont.createFont("NotoSans-Regular.ttf", BaseFont.IDENTITY_H,
        BaseFont.EMBEDDED, false, fontBytes, null);
    var out = new ByteArrayOutputStream();
    var document = new Document();
    PdfWriter.getInstance(document, out);
    document.open();
    try {
      document.add(new Paragraph(title, new Font(font, 16)));
      for (String paragraph : paragraphs) document.add(new Paragraph(paragraph, new Font(font, 11)));
    } finally {
      document.close();
    }
    return out.toByteArray();
  }

  public byte[] appendEvidence(StoredPdf draft,List<String> evidence) throws IOException {
    var out=new ByteArrayOutputStream();
    var doc=new Document();
    var writer=new com.lowagie.text.pdf.PdfCopy(doc,out);
    doc.open();
    try {
      for (byte[] bytes:List.of(read(draft),render("Bằng chứng xác thực",evidence))) {
        var reader=new com.lowagie.text.pdf.PdfReader(bytes);
        try {
          for(int i=1;i<=reader.getNumberOfPages();i++) writer.addPage(writer.getImportedPage(reader,i));
          writer.freeReader(reader);
        } finally { reader.close(); }
      }
    } finally { doc.close(); }
    return out.toByteArray();
  }

  public StoredPdf store(byte[] pdf) {
    if (pdf == null || pdf.length < 5 || pdf.length > MAX_BYTES || pdf[0] != '%' || pdf[1] != 'P'
        || pdf[2] != 'D' || pdf[3] != 'F' || pdf[4] != '-') {
      throw new com.influencermatch.backend.exception.ValidationException("Invalid PDF file");
    }
    try (var parsed = new com.lowagie.text.pdf.PdfReader(pdf)) {
      if (parsed.getNumberOfPages() < 1) throw new IOException("Empty PDF");
    } catch (IOException | RuntimeException failure) {
      throw new com.influencermatch.backend.exception.ValidationException("Invalid PDF document");
    }
    return new StoredPdf(storage.storeContractPdf(pdf), hash(pdf));
  }

  public byte[] read(StoredPdf file) {
    byte[] pdf = storage.readContractPdf(file.key());
    if (!hash(pdf).equals(file.sha256())) throw new IllegalStateException("Contract PDF integrity check failed");
    return pdf;
  }

  public static String hash(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }
}
