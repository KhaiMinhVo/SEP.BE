package com.influencermatch.backend.creator.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.influencermatch.backend.exception.ValidationException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ClaimEvidenceImagesTest {
  private final ClaimEvidenceImages evidence = new ClaimEvidenceImages(null);

  @Test
  void derivesImageTypeFromPngAndJpegBytes() throws Exception {
    var images = evidence.validate(List.of(
        file("application/octet-stream", encoded("png")),
        file("image/png", encoded("jpeg"))));
    assertThat(images).extracting(ClaimEvidenceImages.ImageContent::contentType)
        .containsExactly("image/png", "image/jpeg");
  }

  @Test
  void rejectsInvalidBytesEvenWhenTheyClaimToBePng() {
    assertThatThrownBy(() -> evidence.validate(List.of(file("image/png", new byte[] {1, 2, 3}))))
        .isInstanceOf(ValidationException.class).hasMessageContaining("PNG hoặc JPG");
  }

  @Test
  void checksIndividualAndTotalSizesBeforeAttemptingToDecode() {
    var oversized = file("image/png", new byte[5 * 1024 * 1024 + 1]);
    assertThatThrownBy(() -> evidence.validate(List.of(oversized)))
        .isInstanceOf(ValidationException.class).hasMessageContaining("5 MB");
    var maximum = file("image/png", new byte[5 * 1024 * 1024]);
    assertThatThrownBy(() -> evidence.validate(List.of(maximum, maximum, file("image/png", new byte[] {1}))))
        .isInstanceOf(ValidationException.class).hasMessageContaining("10 MB");
  }

  private static MockMultipartFile file(String type, byte[] bytes) {
    return new MockMultipartFile("images", "screenshot", type, bytes);
  }

  private static byte[] encoded(String format) throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), format, out);
    return out.toByteArray();
  }
}
