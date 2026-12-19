package com.influencermatch.backend.creator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.influencermatch.backend.audit.service.AuditService;
import com.influencermatch.backend.creator.dto.DataQualityDtos.ApproveRequest;
import com.influencermatch.backend.creator.dto.DataQualityDtos.RejectRequest;
import com.influencermatch.backend.creator.dto.DataQualityDtos.AuditReviewRequest;
import com.influencermatch.backend.creator.model.*;
import com.influencermatch.backend.creator.repository.*;
import com.influencermatch.backend.creator.service.DataQualityService;
import com.influencermatch.backend.exception.*;
import com.influencermatch.backend.support.TestActors;
import com.influencermatch.backend.user.enums.Role;
import jakarta.persistence.EntityManager;
import jakarta.validation.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.data.domain.*;
import org.springframework.security.core.context.SecurityContextHolder;

class DataQualityServiceTest {
  final DataQualityRepository metrics=mock(DataQualityRepository.class);
  final CreatorRepository creators=mock(CreatorRepository.class);
  final EntityManager em=mock(EntityManager.class);
  final AuditService audit=mock(AuditService.class);
  final ValidatorFactory factory=Validation.buildDefaultValidatorFactory();
  final com.influencermatch.backend.taxonomy.repository.NicheRepository niches=mock(com.influencermatch.backend.taxonomy.repository.NicheRepository.class);
  final com.influencermatch.backend.audit.repository.AuditLogRepository auditLogs=mock(com.influencermatch.backend.audit.repository.AuditLogRepository.class);
  final DataQualityService service=new DataQualityService(metrics,creators,em,audit,factory.getValidator(),niches,auditLogs);
  final com.influencermatch.backend.user.model.User reviewer=TestActors.user(Role.DATA_MANAGER);
  @BeforeEach void login(){
    TestActors.authenticate(reviewer);
    when(niches.findByNameIgnoreCaseAndActiveTrue(anyString())).thenAnswer(invocation -> {
      var niche=new com.influencermatch.backend.taxonomy.model.Niche();
      niche.setName(invocation.getArgument(0));
      return Optional.of(niche);
    });
  }
  @AfterEach void clear(){SecurityContextHolder.clearContext();factory.close();}
  PublicCreatorMetric pending(){
    var c=Creator.builder().id(UUID.randomUUID()).platform("TIKTOK").userName("koc").build();
    var m=PublicCreatorMetric.builder().id(UUID.randomUUID()).creator(c).creatorType("KOC")
        .niche("Old").dataConfidence(new BigDecimal("0.65")).collectedAt(LocalDateTime.of(2026,1,1,0,0)).build();
    when(metrics.creatorId(m.getId())).thenReturn(Optional.of(c.getId()));
    when(creators.findLockedById(c.getId())).thenReturn(Optional.of(c));
    when(metrics.findLocked(m.getId())).thenReturn(Optional.of(m));
    when(metrics.findFirstByCreatorIdOrderByCollectedAtDescIdDesc(c.getId())).thenReturn(Optional.of(m));return m;
  }
  @Test void approvalKeepsConfidenceAndLocksCreatorBeforeSnapshot(){
    var m=pending();var result=service.approve(m.getId(),new ApproveRequest(" Beauty "));
    assertThat(result.niche()).isEqualTo("Beauty");assertThat(result.dataConfidence()).isEqualByComparingTo("0.65");
    assertThat(result.qualityReviewedBy()).isEqualTo(reviewer.getId());assertThat(result.qualityReviewedAt()).isNotNull();
    InOrder order=inOrder(creators,metrics,em,audit);
    order.verify(metrics).creatorId(m.getId());order.verify(creators).findLockedById(m.getCreator().getId());
    order.verify(metrics).findLocked(m.getId());order.verify(em).refresh(m);
    order.verify(metrics).findFirstByCreatorIdOrderByCollectedAtDescIdDesc(m.getCreator().getId());
    order.verify(metrics).flush();order.verify(audit).record(eq("APPROVE_DATA_QUALITY"),anyString(),eq(m.getId()),any(),any(),anyString());
  }
  @Test void multiNicheApprovalNormalizesAndJoinsCanonicalNames(){
    var m=pending();
    when(niches.findByNameIgnoreCaseAndActiveTrue("Lifestyle")).thenAnswer(inv -> {
      var n = new com.influencermatch.backend.taxonomy.model.Niche();
      n.setName("Lifestyle");
      return Optional.of(n);
    });
    when(niches.findByNameIgnoreCaseAndActiveTrue("Tech")).thenAnswer(inv -> {
      var n = new com.influencermatch.backend.taxonomy.model.Niche();
      n.setName("Technology");
      return Optional.of(n);
    });
    var result=service.approve(m.getId(), new ApproveRequest(" Lifestyle, Tech "));
    assertThat(result.niche()).isEqualTo("Lifestyle, Technology");
    assertThat(m.getNiche()).isEqualTo("Lifestyle, Technology");
    assertThat(m.getCategory()).isEqualTo("LIFESTYLE");
  }
  @ParameterizedTest @ValueSource(strings={"KOC", "KOL"})
  void approvalCanCorrectClassificationAndAuditBothValues(String target){
    var m=pending();
    String original="KOC".equals(target) ? "KOL" : "KOC";
    m.setCreatorType(original);
    var result=service.approve(m.getId(),new ApproveRequest("Beauty",target," Verified channel content "));
    assertThat(result.creatorType()).isEqualTo(target);
    assertThat(result.niche()).isEqualTo("Beauty");
    assertThat(result.dataConfidence()).isEqualByComparingTo("0.65");
    assertThat(result.qualityReviewedBy()).isEqualTo(reviewer.getId());
    assertThat(result.qualityReviewedAt()).isNotNull();
    verify(audit).record(eq("APPROVE_DATA_QUALITY"),eq("PublicCreatorMetric"),eq(m.getId()),
        argThat(value -> value instanceof com.influencermatch.backend.creator.dto.DataQualityDtos.QualityItem before
            && original.equals(before.creatorType())),
        argThat(value -> value instanceof com.influencermatch.backend.creator.dto.DataQualityDtos.QualityItem after
            && target.equals(after.creatorType())),eq("Verified channel content"));
  }
  @ParameterizedTest @ValueSource(strings={"", "  "})
  void correctionRequiresReasonBeforeChangingProfile(String reason){
    var m=pending();
    assertThatThrownBy(()->service.approve(m.getId(),new ApproveRequest("Beauty","KOL",reason)))
        .isInstanceOf(BadRequestException.class);
    assertThat(m.getCreatorType()).isEqualTo("KOC");
    assertThat(m.getNiche()).isEqualTo("Old");
    assertThat(m.getQualityReviewedAt()).isNull();
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }
  @Test void approvalRejectsNonCreatorClassificationBeforeLookup(){
    assertThatThrownBy(()->service.approve(UUID.randomUUID(),new ApproveRequest("Beauty","BRAND","Reason")))
        .isInstanceOf(ConstraintViolationException.class);
    verifyNoInteractions(metrics,creators,em,audit);
  }
  @Test void correctionStillRejectsAlreadyReviewedSnapshot(){
    var m=pending();m.setQualityReviewedAt(LocalDateTime.of(2026,1,2,0,0));
    assertThatThrownBy(()->service.approve(m.getId(),new ApproveRequest("Beauty","KOL","Reason")))
        .isInstanceOf(ConflictException.class);
    assertThat(m.getCreatorType()).isEqualTo("KOC");
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }
  @ParameterizedTest @ValueSource(strings={"brand","nullConfidence","threshold","reviewed","stale"})
  void ineligibleSnapshotDoesNotChangeOrAudit(String kind){
    var m=pending();
    switch(kind){case "brand"->m.setCreatorType("BRAND");case "nullConfidence"->m.setDataConfidence(null);
      case "threshold"->m.setDataConfidence(new BigDecimal("0.7"));case "reviewed"->m.setQualityReviewedAt(LocalDateTime.of(2026,1,2,0,0));
      case "stale"->when(metrics.findFirstByCreatorIdOrderByCollectedAtDescIdDesc(m.getCreator().getId()))
          .thenReturn(Optional.of(PublicCreatorMetric.builder().id(UUID.randomUUID()).build()));}
    var reviewedAt=m.getQualityReviewedAt();var confidence=m.getDataConfidence();
    assertThatThrownBy(()->service.approve(m.getId(),new ApproveRequest("New"))).isInstanceOfSatisfying(BusinessException.class,
        e->assertThat(e.code()).isEqualTo(ErrorCode.DATA_QUALITY_REVIEW_CONFLICT));
    assertThat(m.getNiche()).isEqualTo("Old");assertThat(m.getQualityReviewedAt()).isEqualTo(reviewedAt);
    assertThat(m.getDataConfidence()).isEqualTo(confidence);verify(metrics,never()).flush();verifyNoInteractions(audit);
  }
  @Test void invalidNicheFailsBeforeLookupAndMissingMetricIs404(){
    assertThatThrownBy(()->service.approve(UUID.randomUUID(),new ApproveRequest(" "))).isInstanceOf(ConstraintViolationException.class);
    verifyNoInteractions(metrics,creators,em,audit);
    assertThatThrownBy(()->service.approve(UUID.randomUUID(),new ApproveRequest(null))).isInstanceOf(NotFoundException.class);
    verifyNoInteractions(creators,em,audit);
  }
  @ParameterizedTest @ValueSource(strings={"KOC", "KOL"})
  void unknownNicheWithHighConfidenceCanBeReviewed(String type){
    var m=pending();m.setCreatorType(type);m.setNiche("UNKNOWN");
    m.setDataConfidence(new BigDecimal("0.84"));
    var result=service.approve(m.getId(),new ApproveRequest("Ch?m s?c da"));
    assertThat(result.niche()).isEqualTo("Ch?m s?c da");
    assertThat(result.dataConfidence()).isEqualByComparingTo("0.84");
    assertThat(result.qualityReviewedAt()).isNotNull();
  }
  @Test void pendingClampsPageAndSize(){
    when(metrics.pending(any())).thenReturn(Page.empty());service.pending(-1,1000);
    verify(metrics).pending(PageRequest.of(0,100));
  }
  @Test void pendingReturnsFieldByFieldCompletenessInsteadOfOnlyTheCompositeScore(){
    var m=pending();
    m.getCreator().setAvatarUrl("https://example.test/avatar.jpg");
    m.setBio("Liên hệ công việc: creator@example.test");
    m.setFollowers(12000L);m.setAvgViews(new BigDecimal("4500"));m.setAvgLikes(new BigDecimal("320"));
    m.setCategory("BEAUTY");m.setNiche("Beauty");m.setContact("creator@example.test");
    when(metrics.pending(any())).thenReturn(new PageImpl<>(List.of(m)));

    var item=service.pending(0,10).items().get(0);

    assertThat(item.dataCompleteness().presentCount()).isEqualTo(7);
    assertThat(item.dataCompleteness().totalCount()).isEqualTo(7);
    assertThat(item.dataCompleteness().percent()).isEqualTo(100);
    assertThat(item.dataCompleteness().fields()).allSatisfy(field->assertThat(field.present()).isTrue());
  }
  @Test void incompletePendingProfileListsEachMissingField(){
    var m=pending();
    when(metrics.pending(any())).thenReturn(new PageImpl<>(List.of(m)));

    var completeness=service.pending(0,10).items().get(0).dataCompleteness();

    assertThat(completeness.presentCount()).isZero();
    assertThat(completeness.fields()).extracting("label").containsExactly(
        "Ảnh đại diện","Tiểu sử kênh","Người theo dõi","Lượt xem trung bình",
        "Lượt thích trung bình","Ngành hàng","Liên hệ công việc");
    assertThat(completeness.fields()).extracting("detail").contains(
        "Chưa có ảnh đại diện","Chưa có tiểu sử","Chưa có số người theo dõi","Chưa phân loại ngành hàng");
  }
  @ParameterizedTest @ValueSource(strings={"UNKNOWN", " unknown "})
  void unresolvedNicheCannotBeApproved(String niche){
    var m=pending();
    assertThatThrownBy(()->service.approve(m.getId(),new ApproveRequest(niche))).isInstanceOf(BadRequestException.class);
    assertThat(m.getQualityReviewedAt()).isNull();verifyNoInteractions(audit);
  }
  @ParameterizedTest @ValueSource(strings={"REJECTED", "BRAND", "KOC", "KOL"})
  void rejectionRecordsValidatedClassificationAndReason(String type){
    var m=pending();
    var result=service.reject(m.getId(),new RejectRequest(" Wrong classification ",type));
    assertThat(result.creatorType()).isEqualTo(type);
    assertThat(result.qualityReviewedAt()).isNotNull();
    assertThat(result.qualityReviewedBy()).isEqualTo(reviewer.getId());
    assertThat(result.dataConfidence()).isEqualByComparingTo("0.65");
    verify(audit).record(eq("REJECT_DATA_QUALITY"),anyString(),eq(m.getId()),any(),any(),eq("Wrong classification"));
  }
  @Test void rejectionRejectsMissingReasonAndArbitraryTypesBeforeLookup(){
    assertThatThrownBy(()->service.reject(UUID.randomUUID(),new RejectRequest(" ","BRAND"))).isInstanceOf(ConstraintViolationException.class);
    assertThatThrownBy(()->service.reject(UUID.randomUUID(),new RejectRequest("Reason","ADMIN"))).isInstanceOf(ConstraintViolationException.class);
    verifyNoInteractions(metrics,creators,em,audit);
  }
  @Test void approvalRejectsNamesOutsideActiveManagedTaxonomy(){
    var m=pending();
    when(niches.findByNameIgnoreCaseAndActiveTrue("Invented category")).thenReturn(Optional.empty());
    assertThatThrownBy(()->service.approve(m.getId(),new ApproveRequest("Invented category"))).isInstanceOf(BadRequestException.class);
    assertThat(m.getQualityReviewedAt()).isNull();
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }

  @Test void auditReviewCanKeepHighConfidenceCreatorsOutsidePendingQueue(){
    var m=pending();m.setDataConfidence(new BigDecimal("0.95"));
    var result=service.reviewAuditedCreator(m.getCreator().getId(), new AuditReviewRequest(
        m.getId(),m.getCollectedAt(),"KEEP","Verified original posts","KOL","Beauty"));
    assertThat(result.creatorType()).isEqualTo("KOL");
    assertThat(result.niche()).isEqualTo("Beauty");
    assertThat(result.dataConfidence()).isEqualByComparingTo("0.95");
    assertThat(result.collectedAt()).isEqualTo(m.getCollectedAt());
    assertThat(result.qualityReviewedBy()).isEqualTo(reviewer.getId());
    verify(audit).record(eq("KEEP_AUDITED_CREATOR"),eq("PublicCreatorMetric"),eq(m.getId()),any(),any(),eq("Verified original posts"));
  }

  @Test void auditExclusionPersistsNonCreatorTypeWithoutDeletingEvidence(){
    var m=pending();
    var result=service.reviewAuditedCreator(m.getCreator().getId(), new AuditReviewRequest(
        m.getId(),m.getCollectedAt(),"EXCLUDE","Store catalogue confirmed","BRAND",null));
    assertThat(result.creatorType()).isEqualTo("BRAND");
    assertThat(result.niche()).isEqualTo("Old");
    assertThat(result.dataConfidence()).isEqualByComparingTo("0.65");
    assertThat(result.qualityReviewedAt()).isNotNull();
    verify(audit).record(eq("EXCLUDE_AUDITED_CREATOR"),anyString(),eq(m.getId()),any(),any(),eq("Store catalogue confirmed"));
  }

  @Test void explicitRereviewCanReverseDecisionAndAppendsAudit() {
    var m=pending();
    var previous=LocalDateTime.of(2026,1,2,0,0);
    m.setQualityReviewedAt(previous);
    m.setCreatorType("BRAND");
    var result=service.reviewAuditedCreator(m.getCreator().getId(), new AuditReviewRequest(
        m.getId(),m.getCollectedAt(),"KEEP","Reviewed original content again","KOC","Beauty",previous));
    assertThat(result.creatorType()).isEqualTo("KOC");
    assertThat(result.qualityReviewedAt()).isAfter(previous);
    assertThat(result.collectedAt()).isEqualTo(LocalDateTime.of(2026,1,1,0,0));
    verify(audit).record(eq("KEEP_AUDITED_CREATOR"),anyString(),eq(m.getId()),any(),any(),eq("Reviewed original content again"));
  }

  @Test void rereviewRefusesChangedPreviousDecision() {
    var m=pending();
    var previous=LocalDateTime.of(2026,1,2,0,0);
    m.setQualityReviewedAt(previous.plusSeconds(1));
    assertThatThrownBy(()->service.reviewAuditedCreator(m.getCreator().getId(),new AuditReviewRequest(
        m.getId(),m.getCollectedAt(),"EXCLUDE","Duplicate channel","REJECTED",null,previous)))
        .isInstanceOf(ConflictException.class);
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }

  @ParameterizedTest @ValueSource(strings={"newSnapshot","updatedInPlace","alreadyReviewed"})
  void auditReviewRefusesStaleEvidenceOrExistingManagerDecisions(String conflict){
    var m=pending();
    var expectedId=m.getId();var expectedTime=m.getCollectedAt();
    switch(conflict){
      case "newSnapshot" -> expectedId=UUID.randomUUID();
      case "updatedInPlace" -> expectedTime=expectedTime.minusSeconds(1);
      case "alreadyReviewed" -> m.setQualityReviewedAt(LocalDateTime.now());
    }
    var request=new AuditReviewRequest(expectedId,expectedTime,"EXCLUDE","Reason","REJECTED",null);
    assertThatThrownBy(()->service.reviewAuditedCreator(m.getCreator().getId(),request)).isInstanceOf(ConflictException.class);
    assertThat(m.getCreatorType()).isEqualTo("KOC");
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }

  @Test void auditReviewRejectsInvalidDecisionAndTaxonomyWithoutWriting(){
    assertThatThrownBy(()->service.reviewAuditedCreator(UUID.randomUUID(),new AuditReviewRequest(
        UUID.randomUUID(),LocalDateTime.now(),"KEEP","Reason","BRAND","Beauty"))).isInstanceOf(BadRequestException.class);
    verifyNoInteractions(metrics,creators,em,audit);
    var m=pending();
    when(niches.findByNameIgnoreCaseAndActiveTrue("Inactive")).thenReturn(Optional.empty());
    assertThatThrownBy(()->service.reviewAuditedCreator(m.getCreator().getId(),new AuditReviewRequest(
        m.getId(),m.getCollectedAt(),"KEEP","Reason","KOC","Inactive"))).isInstanceOf(BadRequestException.class);
    assertThat(m.getQualityReviewedAt()).isNull();
    assertThat(m.getCreatorType()).isEqualTo("KOC");
    verify(metrics,never()).flush();verifyNoInteractions(audit);
  }

  @Test void auditReviewAndStatusesRequireClassificationPermission(){
    TestActors.authenticate(TestActors.user(Role.BRAND));
    assertThatThrownBy(()->service.auditReviewStatuses(List.of(UUID.randomUUID()))).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(()->service.reviewAuditedCreator(UUID.randomUUID(),new AuditReviewRequest(
        UUID.randomUUID(),LocalDateTime.now(),"EXCLUDE","Reason","BRAND",null))).isInstanceOf(ForbiddenException.class);
    verifyNoInteractions(metrics,creators,em,audit);
  }
}
