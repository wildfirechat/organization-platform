package cn.wildfirechat.org;

import cn.wildfirechat.org.admin.AdminManageService;
import cn.wildfirechat.org.config.SystemConfigService;
import cn.wildfirechat.org.importer.ImportPrecheck;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * H2 集成测试基类：启动完整 Spring 上下文（三数据源均指向 H2 内存库），提供常用仓储与测试夹具。
 *
 * <p>注意：属性必须与其它 H2 测试类完全一致，才能命中同一个 Spring 测试上下文缓存。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.hikari.jdbc-url=jdbc:h2:mem:org_primary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.hikari.username=sa",
        "spring.datasource.hikari.password=",
        "spring.datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.datasource.hikari.maximum-pool-size=4",
        "spring.secondary-datasource.hikari.jdbc-url=jdbc:h2:mem:org_secondary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.secondary-datasource.hikari.username=sa",
        "spring.secondary-datasource.hikari.password=",
        "spring.secondary-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.im-datasource.hikari.jdbc-url=jdbc:h2:mem:org_im;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.im-datasource.hikari.username=sa",
        "spring.im-datasource.hikari.password=",
        "spring.im-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect.storage_engine=",
        "spring.jpa.show-sql=false",
        "spring.sql.init.mode=always",
        "spring.jpa.defer-datasource-initialization=true",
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
public abstract class H2IntegrationTestSupport {

    @Autowired
    protected Service service;
    @Autowired
    protected AdminManageService adminManageService;
    @Autowired
    protected ScopeService scopeService;
    @Autowired
    protected SystemConfigService systemConfigService;
    @Autowired
    protected ImportPrecheck importPrecheck;
    @Autowired
    protected OrganizationTreeCache organizationTreeCache;

    @Autowired
    protected OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    protected EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    protected RelationshipEntityRepository relationshipEntityRepository;
    @Autowired
    protected EmploymentRepository employmentRepository;
    @Autowired
    protected EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    protected AdminScopeRepository adminScopeRepository;
    @Autowired
    protected UserRepository userRepository;
    @Autowired
    protected SystemConfigRepository systemConfigRepository;
    @Autowired
    protected ImportJobRepository importJobRepository;
    @Autowired
    protected ImportJobErrorRepository importJobErrorRepository;
    @Autowired
    protected SchemaVersionRepository schemaVersionRepository;
    @Autowired
    protected ExecutiveRepository executiveRepository;
    @Autowired
    protected OperationLogEntityRepository operationLogEntityRepository;

    @BeforeEach
    void invalidateTreeCache() {
        organizationTreeCache.invalidate();
    }

    @AfterEach
    void clearSubject() {
        ThreadContext.unbindSubject();
    }

    // ------------------------------------------------------------------ 主体（Shiro）

    /** 绑定一个管理员主体；adminPerm=true 时 isPermitted 全部为 true */
    protected Subject bindAdmin(String account, boolean adminPerm) {
        return bindSubject(account, adminPerm);
    }

    protected Subject bindClient(String employeeId) {
        return bindSubject(employeeId, false);
    }

    private Subject bindSubject(String principal, boolean permitted) {
        Subject subject = mock(Subject.class);
        when(subject.isAuthenticated()).thenReturn(true);
        when(subject.getPrincipal()).thenReturn(principal);
        when(subject.isPermitted(anyString())).thenReturn(permitted);
        ThreadContext.bind(subject);
        return subject;
    }

    // ------------------------------------------------------------------ 数据夹具

    protected OrganizationEntity createCompany(String name) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = 0;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.orgType = OrganizationEntity.TYPE_COMPANY;
        entity.sort = 0;
        entity.createDt = now;
        entity.updateDt = now;
        organizationEntityRepository.save(entity);
        entity.companyId = entity.id;
        organizationEntityRepository.save(entity);
        organizationTreeCache.invalidate();
        return entity;
    }

    protected OrganizationEntity createDepartment(String name, int parentId) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = parentId;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.orgType = OrganizationEntity.TYPE_DEPARTMENT;
        entity.sort = 0;
        entity.companyId = organizationTreeCache.companyOf(parentId);
        entity.createDt = now;
        entity.updateDt = now;
        organizationEntityRepository.save(entity);
        organizationTreeCache.invalidate();
        return entity;
    }

    protected User createAdminUser(String account, String role, int status) {
        User user = new User();
        user.setAccount(account);
        user.setRole(role);
        user.setStatus(status);
        user.setSalt("salt");
        user.setPasswordMd5("md5");
        return userRepository.save(user);
    }

    protected AdminScopeEntity grantScope(String account, int organizationId) {
        AdminScopeEntity scope = new AdminScopeEntity();
        scope.adminAccount = account;
        scope.scopeType = organizationTreeCache.isCompany(organizationId)
                ? AdminScopeEntity.TYPE_COMPANY : AdminScopeEntity.TYPE_DEPARTMENT;
        scope.organizationId = organizationId;
        scope.includeChildren = true;
        scope.createDt = System.currentTimeMillis();
        return adminScopeRepository.save(scope);
    }

    /** 直接落库一个员工（不经过 IM） */
    protected EmployeeEntity createEmployee(String employeeId, String name, String mobile, int organizationId) {
        long now = System.currentTimeMillis();
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = employeeId;
        employee.name = name;
        employee.mobile = mobile;
        employee.gender = 1;
        employee.organizationId = organizationId;
        employee.createDt = now;
        employee.updateDt = now;
        employeeEntityRepository.save(employee);
        return employee;
    }

    /** 直接落库一个“公司 + 部门任职”（不经过 IM），返回雇佣关系 */
    protected EmploymentEntity seedEmployment(String employeeId, int companyId, int departmentId,
                                              boolean primary, int sort, String title, String jobNumber) {
        long now = System.currentTimeMillis();
        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId(employeeId, companyId).orElse(null);
        if (employment == null) {
            employment = new EmploymentEntity();
            employment.employeeId = employeeId;
            employment.companyId = companyId;
            employment.createDt = now;
            employment.startDt = now;
        }
        employment.status = EmploymentEntity.STATUS_ACTIVE;
        employment.endDt = 0;
        employment.title = title;
        employment.jobNumber = jobNumber;
        employment.updateDt = now;
        employmentRepository.save(employment);

        EmploymentDeptEntity dept = new EmploymentDeptEntity();
        dept.employeeId = employeeId;
        dept.departmentId = departmentId;
        dept.companyId = companyId;
        dept.isPrimary = primary;
        dept.sort = sort;
        dept.status = EmploymentDeptEntity.STATUS_ACTIVE;
        dept.createDt = now;
        dept.updateDt = now;
        employmentDeptRepository.save(dept);
        return employment;
    }

    /** 同步一条组织关系（bottom=true 直挂部门 + 祖先链），供读取路径使用 */
    protected void seedRelationships(String employeeId, int departmentId) {
        long now = System.currentTimeMillis();
        java.util.List<Integer> chain = new java.util.ArrayList<>(organizationTreeCache.ancestors(departmentId));
        chain.add(departmentId);
        int parentId = 0;
        for (int depth = 0; depth < chain.size(); depth++) {
            int orgId = chain.get(depth);
            RelationshipEntity relationship = new RelationshipEntity();
            relationship.employeeId = employeeId;
            relationship.organizationId = orgId;
            relationship.depth = depth;
            relationship.parentOrganizationId = parentId;
            relationship.bottom = depth == chain.size() - 1;
            relationship.createDt = now;
            relationship.updateDt = now;
            relationshipEntityRepository.save(relationship);
            parentId = orgId;
        }
    }

    protected Set<Integer> setOf(Integer... values) {
        return new HashSet<>(Arrays.asList(values));
    }
}
