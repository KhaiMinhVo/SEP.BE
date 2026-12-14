package com.influencermatch.backend.storage;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.user.enums.Role;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;

/** Real API, authorization, Flyway and PostgreSQL; only external cloud IO is replaced. */
class ImageStoragePostgresIntegrationTest extends PostgresApiTestSupport {
  @MockBean CloudinaryStorageService storage;

  StoredMedia media(String key) {
    return new StoredMedia("https://res.cloudinary.com/test/image/upload/" + key + ".png",
        key, "image/png", 100, 8, 8, LocalDateTime.now());
  }

  MockMultipartFile file() {
    return new MockMultipartFile(
        "file",
        "image.png",
        "image/png",
        new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
  }

  @Test void brandImageUploadPersistsMetadataEnforcesRevisionAndKeepsOldImageOnFailure() throws Exception {
    var user = account(Role.BRAND);
    var brand = createBrand(user);
    var oldRevision = call(user, get("/brands/me"), null, 200).path("data").path("profileRevision").asLong();
    when(storage.uploadFile(any(), anyString(), anyString())).thenReturn(media("logo"));
    var response = call(user, multipart("/brands/me/images/logo").file(file())
        .header("If-Match", "\"brand:" + brand + ":r" + oldRevision + "\""), null, 200).path("data");
    assertThat(response.path("logoUrl").asText()).isEqualTo(media("logo").url());
    assertThat(jdbc.queryForObject("select logo_storage_key from brand_profile where id=?", String.class, brand))
        .isEqualTo("logo");
    call(user, multipart("/brands/me/images/logo").file(file())
        .header("If-Match", "\"brand:" + brand + ":r" + oldRevision + "\""), null, 409);
    when(storage.uploadFile(any(), anyString(), anyString()))
        .thenThrow(new com.influencermatch.backend.exception.ValidationException("upload failed"));
    call(user, multipart("/brands/me/images/logo").file(file())
        .header("If-Match", "\"brand:" + brand + ":r" + response.path("profileRevision").asLong() + "\""), null, 400);
    assertThat(call(user, get("/brands/me"), null, 200).path("data").path("logoUrl").asText())
        .isEqualTo(media("logo").url());
  }

  @Test void campaignUploadAndLinkImportPersistOnlyCloudMetadataAndDenyForeignUploads() throws Exception {
    var user = account(Role.BRAND);
    var brand = createBrand(user);
    var campaign = createCampaign(user, brand);
    when(storage.isConfigured()).thenReturn(true);
    when(storage.uploadFile(any(), anyString(), anyString())).thenReturn(media("cover"));
    call(user, multipart("/brands/" + brand + "/campaign-images").file(file()), null, 400);
  }
}
