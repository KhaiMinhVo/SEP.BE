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

  @Test
  void rejectsEmptyFileBeforeDecoding() {
    assertThatThrownBy(() -> evidence.validate(List.of(file("image/png", new byte[0]))))
        .isInstanceOf(ValidationException.class).hasMessageContaining("1 byte");
  }

  @Test
  void rejectsReadableGifDespitePngContentType() throws Exception {
    assertThatThrownBy(() -> evidence.validate(List.of(file("image/png", encoded("gif")))))
        .isInstanceOf(ValidationException.class).hasMessageContaining("PNG");
  }

  @Test
  void convertsFileReadFailureToValidationException() throws Exception {
    var upload = org.mockito.Mockito.mock(org.springframework.web.multipart.MultipartFile.class);
    org.mockito.Mockito.when(upload.getSize()).thenReturn(100L);
    org.mockito.Mockito.when(upload.getBytes()).thenThrow(new java.io.IOException("Read failed"));
    assertThatThrownBy(() -> evidence.validate(List.of(upload)))
        .isInstanceOf(ValidationException.class).hasMessageContaining("PNG");
  }

  @Test
  void acceptsExactIndividualAndCombinedByteLimits() throws Exception {
    byte[] png = encoded("png");
    byte[] padded = java.util.Arrays.copyOf(png, 5 * 1024 * 1024);
    var images = evidence.validate(List.of(file("image/png", padded), file("image/png", padded)));
    assertThat(images).hasSize(2);
    assertThat(images).allSatisfy(image -> {
      assertThat(image.contentType()).isEqualTo("image/png");
      assertThat(image.bytes()).containsExactly(padded);
    });
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {4000, 4001})
  void enforcesPixelLimitIndependentlyOfCompressedSize(int width) throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, 4000, BufferedImage.TYPE_BYTE_GRAY), "png", out);
    var upload = file("image/png", out.toByteArray());
    assertThat(upload.getSize()).isLessThan(5 * 1024 * 1024);
    if (width == 4000) {
      assertThat(evidence.validate(List.of(upload))).singleElement()
          .satisfies(image -> assertThat(image.contentType()).isEqualTo("image/png"));
    } else {
      assertThatThrownBy(() -> evidence.validate(List.of(upload)))
          .isInstanceOf(ValidationException.class).hasMessageContaining("16 megapixel");
    }
  }

  private static byte[] encoded(String format) throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), format, out);
    return out.toByteArray();
  }
}
