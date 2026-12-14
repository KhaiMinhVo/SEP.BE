package com.influencermatch.backend.contract;

import com.influencermatch.backend.cooperation.CollaborationVideoStorage;
import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfWriter;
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
