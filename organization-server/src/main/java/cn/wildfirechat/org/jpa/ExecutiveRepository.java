package cn.wildfirechat.org.jpa;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.Collection;
import java.util.List;

/**
 * 高管名单（按公司维度）。
 *
 * <p>t_executive 的主键是 (employee_id, company_id)：同一员工在不同公司可以分别是/不是高管。
 * 员工读取时按“当前展示公司”判断高管标记，不再使用全局高管集合。
 */
public interface ExecutiveRepository extends CrudRepository<ExecutiveEntity, ExecutiveId> {

    List<ExecutiveEntity> findByCompanyId(int companyId);

    @Query("select x from ExecutiveEntity x where x.companyId in ?1")
    List<ExecutiveEntity> findByCompanyIdIn(Collection<Integer> companyIds);

    List<ExecutiveEntity> findByEmployeeId(String employeeId);

    boolean existsByEmployeeIdAndCompanyId(String employeeId, int companyId);

    void deleteByEmployeeId(String employeeId);

    long countByCompanyId(int companyId);

    /** 某公司的高管 ID 集合（一次查询，供员工读取时批量打标记） */
    @Query("select x.employeeId from ExecutiveEntity x where x.companyId = ?1")
    List<String> findExecutiveIdsByCompany(int companyId);

    /** 这批 employeeId 里已经在指定公司高管名单中的（批量添加去重） */
    @Query("select x.employeeId from ExecutiveEntity x where x.companyId = ?1 and x.employeeId in ?2")
    List<String> findExistingExecutiveIds(int companyId, Collection<String> employeeIds);

    /** 某公司的高管列表：与员工表 join，按加入时间倒序 */
    @Query("select e from EmployeeEntity e, ExecutiveEntity x where x.employeeId = e.employeeId "
        + "and x.companyId = ?1 order by x.createdAt desc")
    List<EmployeeEntity> findExecutiveEmployees(int companyId);
}
