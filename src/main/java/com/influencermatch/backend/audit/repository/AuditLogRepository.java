package com.influencermatch.backend.audit.repository;

import com.influencermatch.backend.audit.model.AuditLog;
import java.util.UUID;
import org.springframework.data.jpa.repository.*;

public interface AuditLogRepository
    extends JpaRepository<AuditLog, UUID>, JpaSpecificationExecutor<AuditLog> {
  @Query("select a from AuditLog a where a.entityType='PublicCreatorMetric' and a.entityId in :ids "
      + "and a.action in ('KEEP_AUDITED_CREATOR','EXCLUDE_AUDITED_CREATOR','APPROVE_DATA_QUALITY','REJECT_DATA_QUALITY') "
      + "order by a.createdAt desc,a.id desc")
  java.util.List<AuditLog> qualityDecisions(@org.springframework.data.repository.query.Param("ids") java.util.Collection<UUID> ids);
}
