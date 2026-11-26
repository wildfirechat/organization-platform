package cn.wildfirechat.org.jpa;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface OrganizationEntityRepository extends CrudRepository<OrganizationEntity, Integer> {
    @Query(value = "select * from t_organization where parent_id = ?1 order by sort", nativeQuery = true)
    List<OrganizationEntity> findAllByParentId(int parentId);

    @Query(value = "select * from t_organization where parent_id  = 0 order by sort", nativeQuery = true)
    List<OrganizationEntity> findRootEntity();

    @Query(value = "select * from t_organization where name like CONCAT('%',?1,'%')",
            countQuery = "select count(*) from t_organization where name like CONCAT('%',?1,'%')",
            nativeQuery = true)
    Page<OrganizationEntity> searchEntity(String keyword, Pageable pageable);

    /** 范围搜索：只在给定组织集合内按名称搜索 */
    @Query(value = "select * from t_organization where name like CONCAT('%',?1,'%') and id in (?2)",
            countQuery = "select count(*) from t_organization where name like CONCAT('%',?1,'%') and id in (?2)",
            nativeQuery = true)
    Page<OrganizationEntity> searchEntityInOrganizations(String keyword, Collection<Integer> organizationIds, Pageable pageable);

    @Transactional
    @Modifying
    @Query(value = "update t_organization set member_count = (select count(distinct(employee_id)) from t_relationship where organization_id = ?1) where id = ?1", nativeQuery = true)
    int updateOrganizationMemberCount(int organizationId);

    @Query(value = "select distinct parent_id from t_organization where parent_id in ?1", nativeQuery = true)
    List<Integer> findParentIdsWithChildren(List<Integer> parentIds);

    List<OrganizationEntity> findAll();

    List<OrganizationEntity> findByCompanyId(int companyId);

    List<OrganizationEntity> findByCompanyIdIn(Collection<Integer> companyIds);

    long countByParentId(int parentId);

    long countByCompanyIdAndIdNot(int companyId, int id);

    long countByCompanyId(int companyId);
}
