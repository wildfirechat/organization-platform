package cn.wildfirechat.org.jpa;

import org.springframework.data.repository.CrudRepository;

import java.util.List;

public interface AdminScopeRepository extends CrudRepository<AdminScopeEntity, Long> {

    List<AdminScopeEntity> findByAdminAccount(String adminAccount);

    List<AdminScopeEntity> findByOrganizationId(int organizationId);

    long countByAdminAccount(String adminAccount);

    void deleteByAdminAccount(String adminAccount);
}
