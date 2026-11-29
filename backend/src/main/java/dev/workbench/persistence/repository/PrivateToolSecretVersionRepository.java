package dev.workbench.persistence.repository;

import dev.workbench.persistence.entity.PrivateToolSecretVersionEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 携密工具凭据版本：读写锁隔离由服务层持有，这里只提供行级读取与版本视图。 */
public interface PrivateToolSecretVersionRepository
    extends JpaRepository<PrivateToolSecretVersionEntity, PrivateToolSecretVersionEntity.Key> {

  List<PrivateToolSecretVersionEntity> findByToolIdOrderBySecretVersionDesc(String toolId);

  Optional<PrivateToolSecretVersionEntity> findByToolIdAndSecretVersion(String toolId, int secretVersion);

  /** 读取当前仍有效的最高版本；撤销后即刻不可见。 */
  @Query(
      "select s from PrivateToolSecretVersionEntity s"
          + " where s.toolId = :toolId and s.revokedAt is null"
          + " order by s.secretVersion desc")
  List<PrivateToolSecretVersionEntity> findLiveByToolId(@Param("toolId") String toolId);

  /**
   * 轮换时锁定工具草稿行，串行分配凭据版本。
   *
   * <p>锁在事务内持有到提交，并发的轮换请求只能排队；不加锁会让两个请求抢到同一个版本号。
   */
  @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from PrivateToolEntity t where t.id = :toolId")
  List<dev.workbench.persistence.entity.PrivateToolEntity> lockTool(@Param("toolId") String toolId);
}
