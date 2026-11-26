package cn.wildfirechat.org.jpa;


import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.Collection;

public interface OperationLogEntityRepository extends CrudRepository<OperationLogEntity, Integer> {
    @Query(value = "select * from t_optlog where timestamp >= ?1",
            countQuery = "select count(*) from t_optlog where timestamp >= ?1",
            nativeQuery = true)
    Page<OperationLogEntity> getLogsByPages(long since, Pageable pageable);

    /** 范围日志：0（平台级/历史日志）与可见公司日志 */
    @Query(value = "select * from t_optlog where timestamp >= ?1 and company_id in (?2)",
            countQuery = "select count(*) from t_optlog where timestamp >= ?1 and company_id in (?2)",
            nativeQuery = true)
    Page<OperationLogEntity> getLogsByPagesAndCompanies(long since, Collection<Integer> companyIds, Pageable pageable);
}
