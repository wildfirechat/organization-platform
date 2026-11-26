package cn.wildfirechat.org.jpa;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmploymentRepository extends CrudRepository<EmploymentEntity, EmploymentId> {

    List<EmploymentEntity> findByEmployeeId(String employeeId);

    List<EmploymentEntity> findByEmployeeIdAndStatus(String employeeId, int status);

    Optional<EmploymentEntity> findByEmployeeIdAndCompanyId(String employeeId, int companyId);

    List<EmploymentEntity> findByEmployeeIdIn(Collection<String> employeeIds);

    List<EmploymentEntity> findByEmployeeIdInAndStatus(Collection<String> employeeIds, int status);

    List<EmploymentEntity> findByCompanyIdAndStatus(int companyId, int status);

    Optional<EmploymentEntity> findByCompanyIdAndJobNumberAndStatus(int companyId, String jobNumber, int status);

    @Query("select e from EmploymentEntity e where e.companyId = ?1 and e.status = ?2 and e.jobNumber in ?3")
    java.util.List<EmploymentEntity> findByCompanyIdAndStatusAndJobNumberIn(int companyId, int status,
                                                                           java.util.Collection<String> jobNumbers);

    @Query("select count(e) from EmploymentEntity e where e.employeeId = ?1 and e.status = 0")
    long countActiveByEmployee(String employeeId);

    @Query("select distinct e.companyId from EmploymentEntity e where e.employeeId = ?1 and e.status = 0")
    List<Integer> findActiveCompanyIds(String employeeId);

    @Query("select distinct e.employeeId from EmploymentEntity e where e.companyId in ?1 and e.status = 0")
    List<String> findActiveEmployeeIdsByCompanies(Collection<Integer> companyIds);

    @Query("select distinct e.employeeId from EmploymentEntity e where e.companyId = ?1 and e.status = 0")
    List<String> findActiveEmployeeIdsByCompany(int companyId);
}
