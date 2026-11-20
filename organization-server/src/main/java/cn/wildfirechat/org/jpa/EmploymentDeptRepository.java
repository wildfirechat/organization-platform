package cn.wildfirechat.org.jpa;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.Collection;
import java.util.List;

public interface EmploymentDeptRepository extends CrudRepository<EmploymentDeptEntity, EmploymentDeptId> {

    List<EmploymentDeptEntity> findByEmployeeId(String employeeId);

    List<EmploymentDeptEntity> findByEmployeeIdAndStatus(String employeeId, int status);

    List<EmploymentDeptEntity> findByEmployeeIdAndCompanyIdAndStatus(String employeeId, int companyId, int status);

    List<EmploymentDeptEntity> findByEmployeeIdInAndStatus(Collection<String> employeeIds, int status);

    List<EmploymentDeptEntity> findByEmployeeIdIn(Collection<String> employeeIds);

    List<EmploymentDeptEntity> findByDepartmentIdAndStatus(int departmentId, int status);

    List<EmploymentDeptEntity> findByCompanyIdAndStatus(int companyId, int status);

    @Query("select count(d) from EmploymentDeptEntity d where d.departmentId = ?1 and d.status = 0")
    long countActiveByDepartment(int departmentId);

    @Query("select distinct d.employeeId from EmploymentDeptEntity d where d.departmentId in ?1 and d.status = 0")
    List<String> findActiveEmployeeIdsByDepartments(Collection<Integer> departmentIds);
}
