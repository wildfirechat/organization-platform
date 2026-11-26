package cn.wildfirechat.org.jpa;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.List;
import java.util.Optional;

public interface CompanyRobotRepository extends CrudRepository<CompanyRobotEntity, CompanyRobotId> {

    List<CompanyRobotEntity> findByCompanyIdOrderBySortAsc(int companyId);

    Optional<CompanyRobotEntity> findByCompanyIdAndRobotId(int companyId, String robotId);

    long countByCompanyId(int companyId);

    @Query("select coalesce(max(r.sort), 0) from CompanyRobotEntity r where r.companyId = ?1")
    int maxSort(int companyId);

    void deleteByCompanyIdAndRobotId(int companyId, String robotId);
}
