package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spring 上下文 + H2 集成测试：用内存库验证实体映射、DDL、幂等迁移、原生 SQL（含 IN 集合参数）与组织树缓存。
 *
 * <p>不连接真实 MySQL/达梦；生产库升级前的迁移验证仍需在测试库上跑一遍。
 * 三个数据源都指向不同的 H2 内存库，避免互相干扰（secondary / im 只建连接，不建表）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        // 主库（组织服务自己的库）
        "spring.datasource.hikari.jdbc-url=jdbc:h2:mem:org_primary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.hikari.username=sa",
        "spring.datasource.hikari.password=",
        "spring.datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.datasource.hikari.maximum-pool-size=4",
        // secondary（im-app_server 库）
        "spring.secondary-datasource.hikari.jdbc-url=jdbc:h2:mem:org_secondary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.secondary-datasource.hikari.username=sa",
        "spring.secondary-datasource.hikari.password=",
        "spring.secondary-datasource.hikari.driver-class-name=org.h2.Driver",
        // IM 库
        "spring.im-datasource.hikari.jdbc-url=jdbc:h2:mem:org_im;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.im-datasource.hikari.username=sa",
        "spring.im-datasource.hikari.password=",
        "spring.im-datasource.hikari.driver-class-name=org.h2.Driver",
        // JPA
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect.storage_engine=",
        "spring.jpa.show-sql=false",
        "spring.sql.init.mode=always",
        "spring.jpa.defer-datasource-initialization=true",
        // IM / media / 其他必需配置
        "im.admin_id=admin",
        "im.admin_url=http://127.0.0.1:18080",
        "im.admin_secret=test_secret",
        "im.usage.timezone=Asia/Shanghai",
        "im.session.timestamp-unit=auto",
        "media.server.media_type=-1",
        "media.server_url=",
        "media.access_key=",
        "media.secret_key=",
        "media.bucket_name=",
        "media.bucket_domain=",
        "organization.sync_user_mobile=true",
        "organization.allow_external_staff_access=true",
        "wfc.all_client_support_ssl=false",
        "server.port=0"
})
class MultiCompanyH2IntegrationTests {

    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private AdminScopeRepository adminScopeRepository;
    @Autowired
    private SchemaVersionRepository schemaVersionRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;

    @BeforeEach
    void invalidateCache() {
        organizationTreeCache.invalidate();
    }

    @Test
    void contextLoadsAndMigrationsApplied() {
        int versions = 0;
        for (SchemaVersionEntity ignored : schemaVersionRepository.findAll()) {
            versions++;
        }
        assertEquals(3, versions, "迁移 V1-V3 应已执行");

        // data.sql 的初始管理员已升级为超管
        Optional<User> admin = userRepository.findByAccount("admin");
        assertTrue(admin.isPresent());
        assertEquals(User.ROLE_SUPER_ADMIN, admin.get().getRole());
        assertEquals(0, admin.get().getStatus());
    }

    @Test
    @Transactional
    void organizationTreeCacheComputesCompanyAncestorsAndSubtree() {
        int company = createOrganization("测试公司A", 0);
        int center = createOrganization("技术中心", company);
        int dev = createOrganization("研发部", center);
        int market = createOrganization("市场部", company);
        organizationTreeCache.invalidate();

        assertEquals(company, organizationTreeCache.companyOf(dev));
        assertEquals(Collections.singletonList(company), organizationTreeCache.ancestors(center));
        assertEquals(Arrays.asList(company, center), organizationTreeCache.ancestors(dev));
        Set<Integer> subtree = organizationTreeCache.subtree(company);
        assertTrue(subtree.containsAll(Arrays.asList(company, center, dev, market)));
        assertFalse(organizationTreeCache.subtree(center).contains(market));
        assertTrue(organizationTreeCache.isCompany(company));
        assertFalse(organizationTreeCache.isCompany(center));
    }

    @Test
    @Transactional
    void employmentRoundTripAndActiveCompanyQueries() {
        int company = createOrganization("多公司测试公司", 0);
        int dept = createOrganization("研发部", company);
        long now = System.currentTimeMillis();

        EmploymentEntity employment = new EmploymentEntity();
        employment.employeeId = "emp_multi_1";
        employment.companyId = company;
        employment.title = "工程师";
        employment.jobNumber = "J001";
        employment.status = EmploymentEntity.STATUS_ACTIVE;
        employment.startDt = now;
        employment.createDt = now;
        employment.updateDt = now;
        employmentRepository.save(employment);

        EmploymentEntity left = new EmploymentEntity();
        left.employeeId = "emp_multi_1";
        left.companyId = company + 999;
        left.status = EmploymentEntity.STATUS_LEFT;
        left.endDt = now;
        left.createDt = now;
        left.updateDt = now;
        employmentRepository.save(left);

        EmploymentDeptEntity deptEntity = new EmploymentDeptEntity();
        deptEntity.employeeId = "emp_multi_1";
        deptEntity.departmentId = dept;
        deptEntity.companyId = company;
        deptEntity.isPrimary = true;
        deptEntity.status = EmploymentDeptEntity.STATUS_ACTIVE;
        deptEntity.createDt = now;
        deptEntity.updateDt = now;
        employmentDeptRepository.save(deptEntity);

        assertEquals(Collections.singletonList(company), employmentRepository.findActiveCompanyIds("emp_multi_1"));
        assertEquals(1, employmentRepository.countActiveByEmployee("emp_multi_1"));
        assertTrue(employmentRepository.findByEmployeeIdAndCompanyId("emp_multi_1", company).isPresent());
        assertEquals(Collections.singletonList("emp_multi_1"),
                employmentRepository.findActiveEmployeeIdsByCompanies(Collections.singletonList(company)));
        assertEquals(1, employmentDeptRepository.countActiveByDepartment(dept));
        assertTrue(employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("emp_multi_1", company, EmploymentDeptEntity.STATUS_ACTIVE)
                .get(0).isPrimary);
    }

    @Test
    @Transactional
    void nativeQueriesWithCollectionParameterWork() {
        int company = createOrganization("原生SQL测试公司", 0);
        int dept = createOrganization("一部", company);
        long now = System.currentTimeMillis();
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = "emp_native_1";
        employee.name = "张三";
        employee.mobile = "13800000001";
        employee.email = "zhangsan@example.com";
        employee.gender = 1;
        employee.organizationId = dept;
        employee.createDt = now;
        employee.updateDt = now;
        employeeEntityRepository.save(employee);

        RelationshipEntity relationship = new RelationshipEntity();
        relationship.employeeId = employee.employeeId;
        relationship.organizationId = dept;
        relationship.depth = 1;
        relationship.parentOrganizationId = company;
        relationship.bottom = true;
        relationship.createDt = now;
        relationship.updateDt = now;
        relationshipEntityRepository.save(relationship);

        // 原生 SQL 的 IN (?) 集合参数（范围过滤依赖它）
        Page<EmployeeEntity> byOrganizations = employeeEntityRepository.searchByKeywordAndOrganizations(
                "张", "13800000001", Collections.singletonList(dept), PageRequest.of(0, 10));
        assertEquals(1, byOrganizations.getTotalElements());

        Page<EmployeeEntity> byOrgEmptyKeyword = employeeEntityRepository.searchByOrganizations(
                Collections.singletonList(dept), PageRequest.of(0, 10));
        assertEquals(1, byOrgEmptyKeyword.getTotalElements());

        Page<OrganizationEntity> orgs = organizationEntityRepository.searchEntityInOrganizations(
                "测试", Collections.singletonList(company), PageRequest.of(0, 10));
        assertEquals(1, orgs.getTotalElements());

        // 空结果集合不应报错
        Page<EmployeeEntity> none = employeeEntityRepository.searchByKeywordAndOrganizations(
                "李", "13900000000", Collections.singletonList(company + 12345), PageRequest.of(0, 10));
        assertEquals(0, none.getTotalElements());
    }

    @Test
    @Transactional
    void adminScopeAndOrganizationCompanyAttributionPersist() {
        int company = createOrganization("授权测试公司", 0);
        int dept = createOrganization("市场部", company);

        AdminScopeEntity scope = new AdminScopeEntity();
        scope.adminAccount = "company_admin";
        scope.scopeType = AdminScopeEntity.TYPE_DEPARTMENT;
        scope.organizationId = dept;
        scope.includeChildren = true;
        scope.creator = "admin";
        scope.createDt = System.currentTimeMillis();
        adminScopeRepository.save(scope);

        List<AdminScopeEntity> scopes = adminScopeRepository.findByAdminAccount("company_admin");
        assertEquals(1, scopes.size());
        assertEquals(1, adminScopeRepository.findByOrganizationId(dept).size());
        assertEquals(1, adminScopeRepository.countByAdminAccount("company_admin"));
    }

    private int createOrganization(String name, int parentId) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = parentId;
        entity.sort = 0;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.orgType = parentId == 0 ? OrganizationEntity.TYPE_COMPANY : OrganizationEntity.TYPE_DEPARTMENT;
        entity.createDt = now;
        entity.updateDt = now;
        organizationEntityRepository.save(entity);
        if (parentId == 0) {
            entity.companyId = entity.id;
        } else {
            entity.companyId = organizationTreeCache.companyOf(parentId);
        }
        organizationEntityRepository.save(entity);
        organizationTreeCache.invalidate();
        return entity.id;
    }
}
