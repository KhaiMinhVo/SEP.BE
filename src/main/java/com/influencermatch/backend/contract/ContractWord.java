package com.influencermatch.backend.contract;

import com.influencermatch.backend.exception.ValidationException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import org.springframework.stereotype.Component;

@Component
public class ContractWord {
  public byte[] render(List<String> lines) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      entry(zip, "[Content_Types].xml", """
          <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
          <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
          <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
          </Types>
          """);
      entry(zip, "_rels/.rels", """
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
          </Relationships>
          """);
      var body = new StringBuilder("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
      for (String line : lines) {
        for (String paragraph : line.split("\\R", -1)) {
          body.append("<w:p><w:r><w:t xml:space=\"preserve\">")
              .append(paragraph.replaceAll("[\\p{Cntrl}&&[^\\t]]", "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
              .append("</w:t></w:r></w:p>");
        }
      }
      entry(zip, "word/document.xml", body.append("</w:body></w:document>").toString());
    }
    return bytes.toByteArray();
  }

  private void entry(ZipOutputStream zip, String name, String value) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(value.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  public byte[] pdf(byte[] docx) throws IOException {
    validate(docx);
    Path folder = Files.createTempDirectory("deal-contract-");
    Process converter = null;
    try {
      Path source = Files.write(folder.resolve("contract.docx"), docx);
      converter = new ProcessBuilder("soffice", "-env:UserInstallation=" + folder.resolve("profile").toUri(),
          "--headless", "--convert-to", "pdf", "--outdir", folder.toString(), source.toString())
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
      Path target = folder.resolve("contract.pdf");
      if (!converter.waitFor(25, TimeUnit.SECONDS) || converter.exitValue() != 0 || !Files.isRegularFile(target)
          || Files.size(target) > 15L * 1024 * 1024)
        throw new ValidationException("Không thể tạo PDF từ bản Word đã tải lên.");
      return Files.readAllBytes(target);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted during document conversion", interrupted);
    } finally {
      if (converter != null && converter.isAlive()) {
        converter.descendants().forEach(ProcessHandle::destroyForcibly);
        converter.destroyForcibly();
      }
      try (var paths = Files.walk(folder)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
      }
    }
  }

  private void checkRelationships(byte[] xml) {
    var factory = javax.xml.stream.XMLInputFactory.newFactory();
    factory.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(javax.xml.stream.XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    try {
      var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
      try {
        while (reader.hasNext()) {
          if (reader.next() == javax.xml.stream.XMLStreamConstants.START_ELEMENT
              && "External".equalsIgnoreCase(reader.getAttributeValue(null, "TargetMode"))
              && !java.util.Objects.toString(reader.getAttributeValue(null, "Type"), "").endsWith("/hyperlink"))
            throw new ValidationException("Bản Word chứa liên kết tới tài nguyên bên ngoài.");
        }
      } finally {
        reader.close();
      }
    } catch (javax.xml.stream.XMLStreamException error) {
      throw new ValidationException("Bản Word chứa cấu trúc không hợp lệ.");
    }
  }

  private void validate(byte[] docx) {
    boolean document = false;
    boolean manifest = false;
    long expanded = 0;
    int entries = 0;
    try (var zip = new ZipInputStream(new ByteArrayInputStream(docx))) {
      byte[] buffer = new byte[8192];
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        String name = entry.getName().toLowerCase(java.util.Locale.ROOT);
        if (++entries > 1000 || name.contains("vbaproject") || name.startsWith("word/embeddings/"))
          throw new ValidationException("Bản Word chứa thành phần không được hỗ trợ.");
        var relationships = name.endsWith(".rels") ? new ByteArrayOutputStream() : null;
        for (int n; (n = zip.read(buffer)) != -1;) {
          expanded += n;
          if (expanded > 64L * 1024 * 1024) throw new ValidationException("Bản Word vượt kích thước xử lý.");
          if (relationships != null) relationships.write(buffer, 0, n);
        }
        if (relationships != null) checkRelationships(relationships.toByteArray());
        document |= name.equals("word/document.xml");
        manifest |= name.equals("[content_types].xml");
      }
    } catch (IOException failure) {
      throw new ValidationException("Bản Word không hợp lệ.");
    }
    if (!document || !manifest) throw new ValidationException("Hãy tải lên tệp Word .docx hợp lệ.");
  }
}
