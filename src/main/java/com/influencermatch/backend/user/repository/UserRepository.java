package com.influencermatch.backend.user.repository;

import com.influencermatch.backend.user.controller.*;
import com.influencermatch.backend.user.enums.*;
import com.influencermatch.backend.user.model.*;
import com.influencermatch.backend.user.model.User;
import com.influencermatch.backend.user.service.*;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<User, UUID>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<User> {

  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @org.springframework.data.jpa.repository.Query("select u from User u where u.id=:id")
  Optional<User> findLockedById(@org.springframework.data.repository.query.Param("id") UUID id);

  Optional<User> findByEmail(String email);

  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @org.springframework.data.jpa.repository.Query("select u from User u where u.email=:email")
  Optional<User> findLockedByEmail(@org.springframework.data.repository.query.Param("email") String email);

  @org.springframework.data.jpa.repository.Query(value="select pg_advisory_xact_lock(hashtextextended(cast(:email as text), 391))", nativeQuery=true)
  void lockRegistrationEmail(@org.springframework.data.repository.query.Param("email") String email);

  boolean existsByEmail(String email);

  long countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
      java.time.LocalDateTime from, java.time.LocalDateTime to);

  interface MonthlyCount {
    String getMonth();
    long getTotal();
  }

  default java.util.List<MonthlyCount> countMonthlyGrowth(
      java.time.LocalDateTime from, java.time.LocalDateTime to) {
    // created_at is timestamp WITHOUT time zone. Bind calendar boundaries explicitly:
    // JDBC Calendar conversion must not move a month boundary into the previous day.
    return countMonthlyGrowthRange(from.toString(), to.toString());
  }

  @org.springframework.data.jpa.repository.Query(value = """
      SELECT to_char(created_at, 'YYYY-MM') AS month, count(*) AS total FROM "user"
      WHERE created_at >= CAST(:from AS timestamp) AND created_at < CAST(:to AS timestamp)
      GROUP BY to_char(created_at, 'YYYY-MM')
      """, nativeQuery = true)
  java.util.List<MonthlyCount> countMonthlyGrowthRange(
      @org.springframework.data.repository.query.Param("from") String from,
      @org.springframework.data.repository.query.Param("to") String to);

  long countByRoleAndStatus(Role role, com.influencermatch.backend.user.enums.UserStatus status);

  java.util.List<User> findByRoleAndStatus(Role role, com.influencermatch.backend.user.enums.UserStatus status);

  @org.springframework.data.jpa.repository.Query(
      value = "SELECT id FROM rbac_guard WHERE id=1 FOR UPDATE",
      nativeQuery = true)
  Integer lockRoleChanges();
}
