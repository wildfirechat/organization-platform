package cn.wildfirechat.org.migration;

import cn.wildfirechat.org.H2IntegrationTestSupport;
import cn.wildfirechat.org.jpa.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 存量数据迁移（V1 公司归属 / V2 角色映射 / V3 任职回填）测试。
 *
 * <p>做法：在测试事务里造“升级前”的旧数据（organization 无 company_id、t_employee 带任职旧列、
 * t_relationship 只有 bottom 行、t_user 是旧角色），清空 t_schema_version 后重新执行迁移器，
 * 断言回填结果。事务结束自动回滚，不污染其它测试。
 */
class DataMigrationBackfillTests extends H2IntegrationTestSupport {

    @Autowired
    private DataMigrationRunner dataMigrationRunner;

    private OrganizationEntity legacyOrganization(String name, int parentId) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = parentId;
        entity.createDt = now;
        entity.updateDt = now;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        // 模拟升级前：company_id / org_type 尚未回填（DB 默认值）
        entity.companyId = 0;
        entity.orgType = OrganizationEntity.TYPE_DEPARTMENT;
        organizationEntityRepository.save(entity);
        return entity;
    }

    private EmployeeEntity legacyEmployee(String employeeId, String name, String mobile, int organizationId) {
        long now = System.currentTimeMillis();
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = employeeId;
        employee.name = name;
        employee.mobile = mobile;
        employee.gender = 1;
        employee.organizationId = organizationId;
        employee.title = "主管";
        employee.level = 3;
        employee.jobNumber = "L001";
        employee.joinTime = "2020-01-01";
        employee.office = "北京";
        employee.city = "北京";
        employee.createDt = now;
        employee.updateDt = now;
        employeeEntityRepository.save(employee);
        return employee;
    }

    private void legacyRelationship(String employeeId, int departmentId, int parentId) {
        long now = System.currentTimeMillis();
        RelationshipEntity relationship = new RelationshipEntity();
        relationship.employeeId = employeeId;
        relationship.organizationId = departmentId;
        relationship.depth = 1;
        relationship.parentOrganizationId = parentId;
        relationship.bottom = true;
        relationship.createDt = now;
        relationship.updateDt = now;
        relationshipEntityRepository.save(relationship);
    }

    private void rerunMigration() {
        schemaVersionRepository.deleteAll();
        dataMigrationRunner.run(null);
        organizationTreeCache.invalidate();
    }

    @Test
    @Transactional
    void backfillsCompanyAttributionRolesAndEmployments() {
        OrganizationEntity company = legacyOrganization("迁移测试公司", 0);
        OrganizationEntity dept = legacyOrganization("研发部", company.id);
        legacyEmployee("legacy_emp", "老员工", "13700000001", dept.id);
        legacyRelationship("legacy_emp", dept.id, company.id);

        User legacyAdmin = new User();
        legacyAdmin.setAccount("legacy_admin");
        legacyAdmin.setRole("admin");
        legacyAdmin.setStatus(0);
        legacyAdmin.setSalt("s1");
        legacyAdmin.setPasswordMd5("m1");
        userRepository.save(legacyAdmin);
        User legacyUser = new User();
        legacyUser.setAccount("legacy_user");
        legacyUser.setRole("user");
        legacyUser.setStatus(0);
        legacyUser.setSalt("s2");
        legacyUser.setPasswordMd5("m2");
        userRepository.save(legacyUser);

        rerunMigration();

        OrganizationEntity migratedCompany = organizationEntityRepository.findById(company.id).orElseThrow(IllegalStateException::new);
        assertEquals(company.id, migratedCompany.companyId);
        assertEquals(OrganizationEntity.TYPE_COMPANY, migratedCompany.orgType);
        OrganizationEntity migratedDept = organizationEntityRepository.findById(dept.id).orElseThrow(IllegalStateException::new);
        assertEquals(company.id, migratedDept.companyId);
        assertEquals(OrganizationEntity.TYPE_DEPARTMENT, migratedDept.orgType);

        assertEquals(User.ROLE_SUPER_ADMIN, userRepository.findByAccount("legacy_admin").get().getRole());
        assertEquals(User.ROLE_VIEWER, userRepository.findByAccount("legacy_user").get().getRole());

        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId("legacy_emp", company.id).orElseThrow(IllegalStateException::new);
        assertEquals(EmploymentEntity.STATUS_ACTIVE, employment.status);
        assertEquals("主管", employment.title);
        assertEquals("L001", employment.jobNumber);
        assertEquals("2020-01-01", employment.joinTime);

        List<EmploymentDeptEntity> departments = employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("legacy_emp", company.id, EmploymentDeptEntity.STATUS_ACTIVE);
        assertEquals(1, departments.size());
        assertEquals(dept.id, departments.get(0).departmentId);
        assertTrue(departments.get(0).isPrimary);
    }

    @Test
    @Transactional
    void multiCompanyLegacyEmployeeGetsOneEmploymentPerCompany() {
        OrganizationEntity companyA = legacyOrganization("迁移公司A", 0);
        OrganizationEntity deptA = legacyOrganization("A研发部", companyA.id);
        OrganizationEntity companyB = legacyOrganization("迁移公司B", 0);
        OrganizationEntity deptB = legacyOrganization("B研发部", companyB.id);
        legacyEmployee("legacy_multi", "跨公司员工", "13700000002", deptA.id);
        legacyRelationship("legacy_multi", deptA.id, companyA.id);
        legacyRelationship("legacy_multi", deptB.id, companyB.id);

        rerunMigration();

        assertEquals(2, employmentRepository.findByEmployeeIdAndStatus(
                "legacy_multi", EmploymentEntity.STATUS_ACTIVE).size());
        assertEquals(1, employmentDeptRepository.findByEmployeeIdAndCompanyIdAndStatus(
                "legacy_multi", companyA.id, EmploymentDeptEntity.STATUS_ACTIVE).size());
        assertEquals(1, employmentDeptRepository.findByEmployeeIdAndCompanyIdAndStatus(
                "legacy_multi", companyB.id, EmploymentDeptEntity.STATUS_ACTIVE).size());
    }

    @Test
    @Transactional
    void migrationIsIdempotent() {
        OrganizationEntity company = legacyOrganization("幂等公司", 0);
        OrganizationEntity dept = legacyOrganization("幂等部门", company.id);
        legacyEmployee("legacy_idem", "幂等员工", "13700000003", dept.id);
        legacyRelationship("legacy_idem", dept.id, company.id);

        rerunMigration();
        int firstRunCount = employmentRepository.findByEmployeeId("legacy_idem").size();
        dataMigrationRunner.run(null);
        int secondRunCount = employmentRepository.findByEmployeeId("legacy_idem").size();
        assertEquals(firstRunCount, secondRunCount);
        assertEquals(1, firstRunCount);
        int versions = 0;
        for (SchemaVersionEntity ignored : schemaVersionRepository.findAll()) {
            versions++;
        }
        assertEquals(DataMigrationRunner.LATEST_VERSION, versions);
    }

    @Test
    @Transactional
    void employeeWithoutRelationshipIsBackfilledFromLegacyOrganizationId() {
        OrganizationEntity company = legacyOrganization("无关系公司", 0);
        OrganizationEntity dept = legacyOrganization("无关系部门", company.id);
        legacyEmployee("legacy_no_rel", "无关系员工", "13700000004", dept.id);

        rerunMigration();

        assertTrue(employmentRepository.findByEmployeeIdAndCompanyId("legacy_no_rel", company.id).isPresent());
        List<EmploymentDeptEntity> departments = employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("legacy_no_rel", company.id, EmploymentDeptEntity.STATUS_ACTIVE);
        assertEquals(1, departments.size());
        assertEquals(dept.id, departments.get(0).departmentId);
        assertTrue(departments.get(0).isPrimary);
    }
}
