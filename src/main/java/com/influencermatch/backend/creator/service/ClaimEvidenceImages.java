package com.influencermatch.backend.creator.service;

import com.influencermatch.backend.creator.dto.CreatorClaimDtos.ClaimImage;
import com.influencermatch.backend.exception.NotFoundException;
import com.influencermatch.backend.exception.ValidationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.multipart.MultipartFile;

@Repository
@RequiredArgsConstructor
public class ClaimEvidenceImages {
  private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
  private static final int MAX_TOTAL_BYTES = 10 * 1024 * 1024;
  private static final long MAX_PIXELS = 16_000_000;
  private final JdbcTemplate jdbc;

  public record ImageContent(String contentType, byte[] bytes) {}

  List<ImageContent> validate(List<MultipartFile> files) {
    long total = 0;
    for (var file : files) {
      if (file.isEmpty() || file.getSize() > MAX_IMAGE_BYTES) {
        throw new ValidationException("Mỗi ảnh bằng chứng phải có dung lượng từ 1 byte đến 5 MB.");
      }
      total += file.getSize();
      if (total > MAX_TOTAL_BYTES) {
        throw new ValidationException("Tổng dung lượng ảnh bằng chứng tối đa 10 MB.");
      }
    }
    var images = new ArrayList<ImageContent>(files.size());
    for (var file : files) images.add(readImage(file));
    return images;
  }

  private ImageContent readImage(MultipartFile file) {
    try {
      byte[] bytes = file.getBytes();
      try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) throw invalidImage();
        var reader = readers.next();
        try {
          String type = switch (reader.getFormatName().toLowerCase(java.util.Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpeg" -> "image/jpeg";
            default -> throw invalidImage();
          };
          reader.setInput(input, true, true);
          if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
            throw new ValidationException("Độ phân giải ảnh bằng chứng tối đa 16 megapixel.");
          }
          reader.read(0);
          return new ImageContent(type, bytes);
        } finally {
          reader.dispose();
        }
      }
    } catch (IOException e) {
      throw invalidImage();
    }
  }

  private static ValidationException invalidImage() {
    return new ValidationException("Ảnh bằng chứng phải là tệp PNG hoặc JPG đọc được.");
  }

  List<ClaimImage> insert(UUID claimId, List<ImageContent> images) {
    var saved = new ArrayList<ClaimImage>(images.size());
    for (int index = 0; index < images.size(); index++) {
      var image = images.get(index);
      var id = UUID.randomUUID();
      jdbc.update("INSERT INTO creator_claim_evidence_image (id, claim_id, position, content_type, content) VALUES (?, ?, ?, ?, ?)",
          id, claimId, index, image.contentType(), image.bytes());
      saved.add(new ClaimImage(id));
    }
    return saved;
  }

  List<ClaimImage> list(UUID claimId) {
    return jdbc.query("SELECT id FROM creator_claim_evidence_image WHERE claim_id = ? ORDER BY position",
        (rs, row) -> new ClaimImage(rs.getObject("id", UUID.class)), claimId);
  }

  ImageContent get(UUID claimId, UUID imageId) {
    return jdbc.query("SELECT content_type, content FROM creator_claim_evidence_image WHERE claim_id = ? AND id = ?",
        (rs, row) -> new ImageContent(rs.getString("content_type"), rs.getBytes("content")), claimId, imageId)
        .stream().findFirst().orElseThrow(() -> new NotFoundException("Không tìm thấy ảnh bằng chứng."));
  }
}
