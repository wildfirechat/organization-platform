package cn.wildfirechat.org.jpa;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmployeeEntityRepository extends CrudRepository<EmployeeEntity, String> {
    Optional<EmployeeEntity> findByEmployeeId(String employeeId);

    Optional<EmployeeEntity> findByMobile(String mobile);

    Optional<EmployeeEntity> findByEmail(String email);

    List<EmployeeEntity> findByMobileIn(Collection<String> mobiles);

    List<EmployeeEntity> findByEmailIn(Collection<String> emails);

    @Query(value = "select distinct mobile from t_employee where mobile in ?1", nativeQuery = true)
    List<String> findExistingMobiles(Collection<String> mobiles);

    @Query(value = "select distinct employee_id from t_employee where employee_id in ?1", nativeQuery = true)
    List<String> findExistingEmployeeIds(Collection<String> employeeIds);

    @Query(value = "select distinct email from t_employee where email in ?1", nativeQuery = true)
    List<String> findExistingEmails(Collection<String> emails);


    @Query(value = "select * from t_employee where employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?1 and bottom = true) order by sort", nativeQuery = true)
    List<EmployeeEntity> findByOrganizationId(int organizationId);

    /**
     * 未分配员工：没有任何一条关系指向现存组织。
     * 历史删除部门/公司后可能产生（关系指向已删除组织），管理后台用“未分配员工”节点统一展示和处理。
     */
    @Query(value = "select * from t_employee e where not exists ("
            + " select 1 from t_relationship r join t_organization o on r.organization_id = o.id"
            + " where r.employee_id = e.employee_id) order by e.employee_id asc",
            countQuery = "select count(*) from t_employee e where not exists ("
            + " select 1 from t_relationship r join t_organization o on r.organization_id = o.id"
            + " where r.employee_id = e.employee_id)",
            nativeQuery = true)
    Page<EmployeeEntity> findUnassignedEmployees(Pageable pageable);

    @Query(value = "select * from t_employee where (name like CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?3 ) order by sort asc, employee_id asc",
            countQuery = "select count(*) from t_employee where (name like  CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?3 )",
            nativeQuery = true)
    Page<EmployeeEntity> searchByKeywordAndOrganization(String nameKeyword, String mobileKeyword, int organizationId, Pageable pageable);

    @Query(value = "select * from t_employee where (name LIKE CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?3 and bottom = true ) order by sort asc, employee_id asc",
            countQuery = "select count(*) from t_employee where (name like  CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?3 and bottom = true )",
            nativeQuery = true)
    Page<EmployeeEntity> searchByKeywordAndOrganizationRoot(String nameKeyword, String mobileKeyword, int organizationId, Pageable pageable);

    @Query(value = "select * from t_employee where (name like  CONCAT('%',?1,'%') escape '!' or mobile = ?2) order by sort asc, employee_id asc",
            countQuery = "select count(*) from t_employee where (name like  CONCAT('%',?1,'%') escape '!' or mobile = ?2)",
            nativeQuery = true)
    Page<EmployeeEntity> searchByKeyword(String nameKeyword, String mobileKeyword, Pageable pageable);

    /** 范围搜索：只在给定组织集合内按关键字搜索（管理员/客户端范围过滤用） */
    @Query(value = "select * from t_employee where (name like CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id in (?3)) order by sort asc, employee_id asc",
            countQuery = "select count(*) from t_employee where (name like CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id in (?3))",
            nativeQuery = true)
    Page<EmployeeEntity> searchByKeywordAndOrganizations(String nameKeyword, String mobileKeyword, Collection<Integer> organizationIds, Pageable pageable);

    /** 范围搜索（仅直属成员）：只在给定组织集合内按关键字搜索 */
    @Query(value = "select * from t_employee where (name like CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id in (?3) and bottom = true) order by sort asc, employee_id asc",
            countQuery = "select count(*) from t_employee where (name like CONCAT('%',?1,'%') escape '!' or mobile = ?2) and employee_id in (select distinct(employee_id) from t_relationship where organization_id in (?3) and bottom = true)",
            nativeQuery = true)
    Page<EmployeeEntity> searchByKeywordAndOrganizationsBottom(String nameKeyword, String mobileKeyword, Collection<Integer> organizationIds, Pageable pageable);

    @Query(value = "select * from t_employee where employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?1) order by sort asc, employee_id asc",
            countQuery = "select count(distinct(employee_id)) from t_relationship where organization_id = ?1",
            nativeQuery = true)
    Page<EmployeeEntity> searchByOrganization(int organizationId, Pageable pageable);

    @Query(value = "select * from t_employee where employee_id in (select distinct(employee_id) from t_relationship where organization_id = ?1 and bottom = true) order by sort asc, employee_id asc",
            countQuery = "select count(distinct(employee_id)) from t_relationship where organization_id = ?1 and bottom = true",
            nativeQuery = true)
    Page<EmployeeEntity> searchByOrganizationRoot(int organizationId, Pageable pageable);

    /** 范围搜索（空关键字）：只在给定组织集合内分页 */
    @Query(value = "select * from t_employee where employee_id in (select distinct(employee_id) from t_relationship where organization_id in (?1)) order by sort asc, employee_id asc",
            countQuery = "select count(distinct(employee_id)) from t_relationship where organization_id in (?1)",
            nativeQuery = true)
    Page<EmployeeEntity> searchByOrganizations(Collection<Integer> organizationIds, Pageable pageable);
}
