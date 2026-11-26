package cn.wildfirechat.org;

import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 服务层「范围 / 越权 / 可见性 / 离职」端到端测试（H2 + 模拟 Shiro 主体）。
 *
 * <p>覆盖矩阵：
 * <ul>
 *   <li>管理端读：根公司、组织详情、祖先只读、搜索、成员、员工详情/搜索/关系、高管、日志、导入任务；</li>
 *   <li>管理端写：建/改/移/删组织、部门领导、调部门、移出部门、本公司离职、全局删除的越权拒绝；</li>
 *   <li>客户端：全部可见 / 本公司可见 / 外部人员无任职 / 多公司员工；</li>
 *   <li>只读管理员（viewer）不能写；通讯录版本号自增。</li>
 * </ul>
 * 不做真实 IM 调用：创建员工/部门领导的“自动关联”路径需要 IM，归入手工联调用例。
 */
class ServiceScopeEnforcementH2Tests extends H2IntegrationTestSupport {

    private static final String SUPER_ADMIN = "admin";

    private static class Fixture {
        OrganizationEntity companyA;
        OrganizationEntity center;
        OrganizationEntity dev;
        OrganizationEntity market;
        OrganizationEntity companyB;
        OrganizationEntity deptB;
    }

    private Fixture fixture() {
        Fixture f = new Fixture();
        f.companyA = createCompany("范围测试公司A");
        f.center = createDepartment("技术中心", f.companyA.id);
        f.dev = createDepartment("研发部", f.center.id);
        f.market = createDepartment("市场部", f.companyA.id);
        f.companyB = createCompany("范围测试公司B");
        f.deptB = createDepartment("B研发部", f.companyB.id);
        return f;
    }

    private void assertNoRight(RestResult result) {
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, result.getCode(),
                () -> "应返回没有权限，实际：" + result.getCode() + " " + result.getMessage());
    }

    @FunctionalInterface
    private interface ServiceCall {
        RestResult run() throws Exception;
    }

    /**
     * 越权断言：写接口可能返回“没有权限”，也可能抛 ScopeDeniedException（由全局异常处理转 14），
     * 两种都视为正确拒绝；其它结果一律失败。
     */
    private void assertDenied(ServiceCall call) {
        try {
            RestResult result = call.run();
            assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, result.getCode(),
                    () -> "应拒绝越权操作，实际：" + result.getCode() + " " + result.getMessage());
        } catch (ScopeDeniedException e) {
            // 预期内
        } catch (Exception e) {
            fail("应拒绝越权操作，实际抛出：" + e);
        }
    }

    private void assertOk(RestResult result) {
        assertEquals(RestResult.RestCode.SUCCESS.code, result.getCode(),
                () -> "应成功，实际：" + result.getCode() + " " + result.getMessage());
    }

    @SuppressWarnings("unchecked")
    private List<OrganizationPojo> organizations(RestResult result) {
        return (List<OrganizationPojo>) result.getResult();
    }

    @SuppressWarnings("unchecked")
    private List<EmployeePojo> employees(RestResult result) {
        return (List<EmployeePojo>) result.getResult();
    }

    private EmployeePojo employeeDetail(String employeeId) {
        RestResult result = service.queryEmployee(employeeId);
        assertOk(result);
        return (EmployeePojo) result.getResult();
    }

    // ------------------------------------------------------------------ 管理端读：组织

    @Test
    @Transactional
    void departmentAdminSeesOnlyVisibleRootCompanyWithNavOnlyFields() throws Exception {
        Fixture f = fixture();
        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(1, roots.size());
        assertEquals(f.companyA.id, roots.get(0).id);
        // 祖先公司只是导航节点：不返回领导/人数/群等业务字段
        assertTrue(roots.get(0).navOnly);
        assertNull(roots.get(0).managerId);
        assertNull(roots.get(0).groupId);
        assertEquals(0, roots.get(0).memberCount);
    }

    @Test
    @Transactional
    void companyAdminSeesCompanyWithFullFields() throws Exception {
        Fixture f = fixture();
        f.companyA.managerId = "someone";
        organizationEntityRepository.save(f.companyA);
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(1, roots.size());
        assertEquals(f.companyA.id, roots.get(0).id);
        assertFalse(roots.get(0).navOnly);
    }

    @Test
    @Transactional
    void ancestorOrganizationDetailIsNavigationOnly() throws Exception {
        Fixture f = fixture();
        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        RestResult result = service.queryOrganizationEx(f.companyA.id);
        assertOk(result);
        OrganizationWithChildren detail = (OrganizationWithChildren) result.getResult();
        assertTrue(detail.organization.navOnly);
        assertTrue(detail.employees.isEmpty());
        assertTrue(detail.subOrganizations.isEmpty());
    }

    @Test
    @Transactional
    void scopedDepartmentReturnsMembersAndChildren() throws Exception {
        Fixture f = fixture();
        OrganizationEntity group = createDepartment("研发一组", f.dev.id);
        EmployeeEntity employee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment(employee.employeeId, f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships(employee.employeeId, f.dev.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        RestResult result = service.queryOrganizationEx(f.dev.id);
        assertOk(result);
        OrganizationWithChildren detail = (OrganizationWithChildren) result.getResult();
        assertFalse(detail.organization.navOnly);
        assertEquals(1, detail.employees.size());
        assertEquals("emp_dev", detail.employees.get(0).employeeId);
        assertEquals(1, detail.subOrganizations.size());
        assertEquals(group.id, detail.subOrganizations.get(0).id);
    }

    @Test
    @Transactional
    void outOfScopeOrganizationReadsAreDenied() throws Exception {
        Fixture f = fixture();
        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        assertNoRight(service.queryOrganizationEx(f.market.id));
        assertNoRight(service.queryOrganization(f.market.id));
        assertNoRight(service.organizationEmployees(f.market.id));
        assertTrue(((List<?>) service.organizationBatchEmployees(
                java.util.Collections.singletonList(f.market.id)).getResult()).isEmpty());
        assertNoRight(service.getTodayUsage(f.companyA.id, 0, 20));

        PageResponse<OrganizationPojo> search = (PageResponse<OrganizationPojo>)
                service.searchOrganization("市场", 0, 20).getResult();
        assertTrue(search.contents.stream().noneMatch(o -> o.id == f.market.id));
    }

    // ------------------------------------------------------------------ 管理端读：员工

    @Test
    @Transactional
    void employeeReadsAreScoped() throws Exception {
        Fixture f = fixture();
        EmployeeEntity devEmployee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);
        EmployeeEntity marketEmployee = createEmployee("emp_market", "李四", "13800000002", f.market.id);
        seedEmployment("emp_market", f.companyA.id, f.market.id, true, 0, "市场", "J002");
        seedRelationships("emp_market", f.market.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        // 范围内的员工可读
        EmployeePojo detail = employeeDetail("emp_dev");
        assertEquals(f.companyA.id, detail.companyId);
        assertEquals(f.dev.id, detail.organizationId);

        // 范围外的员工：详情、搜索、按部门查询都不可见
        assertNoRight(service.queryEmployee("emp_market"));
        assertNoRight(service.queryEmployeeEx("emp_market"));
        assertNoRight(service.queryEmployeeRelationship("emp_market"));
        // 跨范围关键字搜索是“过滤为空”，不是报错
        PageResponse<EmployeePojo> crossScope = (PageResponse<EmployeePojo>)
                service.searchEmployee("李四", 0, false, 0, 20).getResult();
        assertEquals(0, crossScope.totalCount);
        // 直接按范围外部门查询是越权
        assertNoRight(service.searchEmployee("", f.market.id, false, 0, 20));

        PageResponse<EmployeePojo> search = (PageResponse<EmployeePojo>)
                service.searchEmployee("", 0, false, 0, 50).getResult();
        assertTrue(search.contents.stream().anyMatch(e -> "emp_dev".equals(e.employeeId)));
        assertTrue(search.contents.stream().noneMatch(e -> "emp_market".equals(e.employeeId)));
        assertEquals(1, search.totalCount);
    }

    @Test
    @Transactional
    void batchEmployeeQueryFiltersOutOfScope() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        createEmployee("emp_market", "李四", "13800000002", f.market.id);
        seedEmployment("emp_market", f.companyA.id, f.market.id, true, 0, "市场", "J002");

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        List<EmployeePojo> list = employees(service.queryListEmployee(
                java.util.Arrays.asList("emp_dev", "emp_market")));
        assertEquals(1, list.size());
        assertEquals("emp_dev", list.get(0).employeeId);
    }

    @Test
    @Transactional
    void employeeViewChoosesVisibleCompanyAndHidesOtherCompanyEmployment() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_multi", "王五", "13800000003", f.dev.id);
        seedEmployment("emp_multi", f.companyA.id, f.dev.id, true, 0, "A公司职位", "A001");
        seedEmployment("emp_multi", f.companyB.id, f.deptB.id, true, 0, "B公司职位", "B001");
        seedRelationships("emp_multi", f.dev.id);

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        EmployeePojo detail = employeeDetail("emp_multi");
        assertEquals(f.companyA.id, detail.companyId);
        assertEquals("A公司职位", detail.title);
        assertNotEquals("B001", detail.jobNumber);
        // 跨公司人员的全局资料对普通管理员只读
        assertFalse(detail.globalProfileEditable);
    }

    @Test
    @Transactional
    void globalProfileEditableOnlyForSingleCompanyManagedByCurrentAdmin() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_single", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_single", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");

        // 公司级管理员：单公司员工的全局资料可编辑
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);
        assertTrue(employeeDetail("emp_single").globalProfileEditable);

        // 部门级管理员：不管理公司节点，全局资料只读
        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);
        assertFalse(employeeDetail("emp_single").globalProfileEditable);

        // 超管可编辑
        bindAdmin(SUPER_ADMIN, true);
        assertTrue(employeeDetail("emp_single").globalProfileEditable);
    }

    @Test
    @Transactional
    void employeeRelationshipsFilteredToReadableOrganizations() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_multi", "王五", "13800000003", f.dev.id);
        seedEmployment("emp_multi", f.companyA.id, f.dev.id, true, 0, "A", "A001");
        seedEmployment("emp_multi", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_multi", f.dev.id);
        seedRelationships("emp_multi", f.deptB.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        RestResult result = service.queryEmployeeRelationship("emp_multi");
        assertOk(result);
        @SuppressWarnings("unchecked")
        List<RelationshipPojo> relationships = (List<RelationshipPojo>) result.getResult();
        assertFalse(relationships.isEmpty());
        assertTrue(relationships.stream().allMatch(r -> r.organizationId == f.dev.id
                || r.organizationId == f.center.id || r.organizationId == f.companyA.id));
        assertTrue(relationships.stream().noneMatch(r -> r.organizationId == f.deptB.id));
    }

    // ------------------------------------------------------------------ 管理端读：高管 / 日志 / 导入任务

    @Test
    @Transactional
    void executiveListIsScoped() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        createEmployee("emp_b", "李四", "13800000002", f.deptB.id);
        seedEmployment("emp_b", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        saveExecutive("emp_dev", f.companyA.id);
        saveExecutive("emp_b", f.companyB.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        @SuppressWarnings("unchecked")
        List<ExecutivePojo> list = (List<ExecutivePojo>) service.listExecutives(f.companyA.id).getResult();
        assertEquals(1, list.size());
        assertEquals("emp_dev", list.get(0).employeeId);
        assertEquals(f.companyA.id, list.get(0).companyId);

        // 不在可见范围内的公司，不能查看该公司高管
        RestResult denied = service.listExecutives(f.companyB.id);
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, denied.getCode());
    }

    @Test
    @Transactional
    void operationLogsAreScopedByVisibleCompany() throws Exception {
        Fixture f = fixture();
        saveLog("创建部门", f.companyA.id, "organization", "1", true);
        saveLog("创建部门", f.companyB.id, "organization", "2", true);
        saveLog("平台操作", 0, null, null, true);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        PageResponse<OperationLogPojo> page = (PageResponse<OperationLogPojo>) service.getLogs(0, 50).getResult();
        String visibleCompanyLog = "公司:" + f.companyA.id;
        String hiddenCompanyLog = "公司:" + f.companyB.id;
        assertTrue(page.contents.stream().anyMatch(l -> l.id > 0 && l.operation.equals("平台操作")));
        // 只能看到 A 公司日志，不能看到 B 公司日志
        assertTrue(page.contents.stream().anyMatch(l -> visibleCompanyLog.equals(l.value)));
        assertTrue(page.contents.stream().noneMatch(l -> hiddenCompanyLog.equals(l.value)));
    }

    @Test
    @Transactional
    void importJobCanOnlyBeQueriedByItsOwner() throws Exception {
        Fixture f = fixture();
        ImportJobEntity otherJob = saveImportJob("other_admin");
        ImportJobEntity ownJob = saveImportJob("dept_admin");

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        assertNoRight(service.queryImportJob(otherJob.jobId));
        assertNoRight(service.queryImportJobErrors(otherJob.jobId, 0, 20));
        assertOk(service.queryImportJob(ownJob.jobId));

        // 超管可查全部
        bindAdmin(SUPER_ADMIN, true);
        assertOk(service.queryImportJob(otherJob.jobId));
    }

    // ------------------------------------------------------------------ 管理端写：越权拒绝

    @Test
    @Transactional
    void outOfScopeOrganizationWritesAreDenied() throws Exception {
        Fixture f = fixture();
        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        OrganizationPojo create = new OrganizationPojo();
        create.name = "越权部门";
        create.parentId = f.market.id;
        assertDenied(() -> service.createOrganization(create));

        OrganizationPojo update = organizationPojo(f.market);
        update.name = "改名";
        assertDenied(() -> service.updateOrganization(update));

        assertDenied(() -> service.deleteOrganization(f.market.id));
        assertDenied(() -> service.moveOrganization(f.dev.id, f.market.id));
        assertDenied(() -> service.setOrganizationManager(f.market.id, "emp_dev"));
        assertDenied(() -> service.createOrganizationGroup(f.market.id, "g1"));
        assertDenied(() -> service.dismissOrganizationGroup(f.market.id));
        assertDenied(() -> service.repairOrganizationGroup(f.market.id));
    }

    @Test
    @Transactional
    void normalAdminCannotCreateRootCompany() throws Exception {
        Fixture f = fixture();
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        OrganizationPojo create = new OrganizationPojo();
        create.name = "新公司";
        create.parentId = 0;
        assertDenied(() -> service.createOrganization(create));
    }

    @Test
    @Transactional
    void inScopeOrganizationWritesSucceed() throws Exception {
        Fixture f = fixture();
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        OrganizationPojo create = new OrganizationPojo();
        create.name = "新部门";
        create.parentId = f.dev.id;
        RestResult created = service.createOrganization(create);
        assertOk(created);
        int newId = ((OrganizationId) created.getResult()).organizationId;
        organizationTreeCache.invalidate();
        assertEquals(f.companyA.id, organizationTreeCache.companyOf(newId));
        assertEquals(OrganizationEntity.TYPE_DEPARTMENT,
                organizationEntityRepository.findById(newId).get().orgType);

        OrganizationPojo update = organizationPojo(f.market);
        update.name = "市场部改名";
        assertOk(service.updateOrganization(update));
        assertEquals("市场部改名", organizationEntityRepository.findById(f.market.id).get().name);

        assertOk(service.deleteOrganization(newId));
    }

    @Test
    @Transactional
    void setManagerRequiresEmployeeInDepartment() throws Exception {
        Fixture f = fixture();
        EmployeeEntity employee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        assertOk(service.setOrganizationManager(f.dev.id, "emp_dev"));
        assertEquals("emp_dev", organizationEntityRepository.findById(f.dev.id).get().managerId);
    }

    // ------------------------------------------------------------------ 员工写操作

    @Test
    @Transactional
    void moveEmployeeWithinCompanySucceedsAndKeepsScopedRelationships() throws Exception {
        Fixture f = fixture();
        EmployeeEntity employee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        assertOk(service.moveEmployee("emp_dev", java.util.Collections.singletonList(f.market.id)));

        List<EmploymentDeptEntity> departments = employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("emp_dev", f.companyA.id, EmploymentDeptEntity.STATUS_ACTIVE);
        assertEquals(1, departments.size());
        assertEquals(f.market.id, departments.get(0).departmentId);
        assertEquals(f.market.id, employeeEntityRepository.findById("emp_dev").get().organizationId);
    }

    @Test
    @Transactional
    void moveEmployeeToOutOfScopeDepartmentIsDenied() throws Exception {
        Fixture f = fixture();
        EmployeeEntity employee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        assertNoRight(service.moveEmployee("emp_dev", java.util.Collections.singletonList(f.market.id)));
    }

    @Test
    @Transactional
    void removeLastDepartmentInCompanyEndsEmploymentAndKeepsOtherCompany() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_multi", "王五", "13800000003", f.dev.id);
        seedEmployment("emp_multi", f.companyA.id, f.dev.id, true, 0, "A", "A001");
        seedEmployment("emp_multi", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_multi", f.dev.id);
        seedRelationships("emp_multi", f.deptB.id);

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        assertOk(service.removeFromDepartment("emp_multi", f.dev.id));

        EmploymentEntity companyA = employmentRepository.findByEmployeeIdAndCompanyId("emp_multi", f.companyA.id).get();
        assertEquals(EmploymentEntity.STATUS_LEFT, companyA.status);
        EmploymentEntity companyB = employmentRepository.findByEmployeeIdAndCompanyId("emp_multi", f.companyB.id).get();
        assertEquals(EmploymentEntity.STATUS_ACTIVE, companyB.status);
        assertEquals(1, employmentRepository.countActiveByEmployee("emp_multi"));
    }

    @Test
    @Transactional
    void leaveCompanyKeepsImUserWhenOtherCompanyActive() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_multi", "王五", "13800000003", f.dev.id);
        seedEmployment("emp_multi", f.companyA.id, f.dev.id, true, 0, "A", "A001");
        seedEmployment("emp_multi", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_multi", f.dev.id);
        seedRelationships("emp_multi", f.deptB.id);

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        assertOk(service.leaveCompany("emp_multi", f.companyA.id));
        assertEquals(EmploymentEntity.STATUS_LEFT,
                employmentRepository.findByEmployeeIdAndCompanyId("emp_multi", f.companyA.id).get().status);
        assertEquals(EmploymentEntity.STATUS_ACTIVE,
                employmentRepository.findByEmployeeIdAndCompanyId("emp_multi", f.companyB.id).get().status);
        // 其他公司的关系保留
        List<RelationshipEntity> relationships = relationshipEntityRepository.getEmployeeRelationships("emp_multi");
        assertTrue(relationships.stream().allMatch(r -> organizationTreeCache.companyOf(r.organizationId) == f.companyB.id));
    }

    @Test
    @Transactional
    void leaveCompanyRequiresWholeCompanyScope() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);

        createAdminUser("dept_admin", User.ROLE_ADMIN, 0);
        grantScope("dept_admin", f.dev.id);
        bindAdmin("dept_admin", true);

        assertDenied(() -> service.leaveCompany("emp_dev", f.companyA.id));
    }

    @Test
    @Transactional
    void globalDeleteIsSuperAdminOnly() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);

        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);
        assertDenied(() -> service.deleteEmployee("emp_dev", false));

        bindAdmin(SUPER_ADMIN, true);
        assertOk(service.deleteEmployee("emp_dev", false));
        assertFalse(employeeEntityRepository.findById("emp_dev").isPresent());
        assertTrue(employmentRepository.findByEmployeeId("emp_dev").isEmpty());
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("emp_dev").isEmpty());
    }

    @Test
    @Transactional
    void viewerIsReadOnly() throws Exception {
        Fixture f = fixture();
        createAdminUser("viewer1", User.ROLE_VIEWER, 0);
        bindAdmin("viewer1", true);

        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(2, roots.size(), "只读管理员可见全部公司");

        OrganizationPojo create = new OrganizationPojo();
        create.name = "只读管理员建部门";
        create.parentId = f.dev.id;
        assertDenied(() -> service.createOrganization(create));
    }

    // ------------------------------------------------------------------ 客户端可见性

    @Test
    @Transactional
    void clientAllVisibleModeKeepsLegacyBehaviour() throws Exception {
        Fixture f = fixture();
        EmployeeEntity devEmployee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);
        EmployeeEntity marketEmployee = createEmployee("emp_market", "李四", "13800000002", f.market.id);
        seedEmployment("emp_market", f.companyA.id, f.market.id, true, 0, "市场", "J002");
        seedRelationships("emp_market", f.market.id);

        bindClient("emp_dev");
        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(2, roots.size());

        PageResponse<EmployeePojo> search = (PageResponse<EmployeePojo>)
                service.searchEmployee("李四", 0, false, 0, 50).getResult();
        assertTrue(search.contents.stream().anyMatch(e -> "emp_market".equals(e.employeeId)));
    }

    @Test
    @Transactional
    void clientOwnCompanyModeOnlySeesOwnCompany() throws Exception {
        Fixture f = fixture();
        EmployeeEntity devEmployee = createEmployee("emp_dev", "张三", "13800000001", f.dev.id);
        seedEmployment("emp_dev", f.companyA.id, f.dev.id, true, 0, "工程师", "J001");
        seedRelationships("emp_dev", f.dev.id);
        EmployeeEntity marketEmployee = createEmployee("emp_market", "李四", "13800000002", f.market.id);
        seedEmployment("emp_market", f.companyA.id, f.market.id, true, 0, "市场", "J002");
        seedRelationships("emp_market", f.market.id);
        EmployeeEntity companyBEmployee = createEmployee("emp_b", "公司B员工", "13800000009", f.deptB.id);
        seedEmployment("emp_b", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_b", f.deptB.id);
        systemConfigService.setClientVisibility(SystemConfigEntity.VISIBILITY_OWN_COMPANY);

        bindClient("emp_dev");
        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(1, roots.size());
        assertEquals(f.companyA.id, roots.get(0).id);

        // 本公司（含同级部门）全部可见
        assertEquals("emp_market", employeeDetail("emp_market").employeeId);
        // 其它公司不可见
        assertNoRight(service.queryOrganizationEx(f.companyB.id));
        assertNoRight(service.queryEmployee("emp_b"));
        PageResponse<EmployeePojo> crossScope = (PageResponse<EmployeePojo>)
                service.searchEmployee("公司B员工", 0, false, 0, 20).getResult();
        assertEquals(0, crossScope.totalCount);

        EmployeePojo own = employeeDetail("emp_dev");
        assertEquals(f.companyA.id, own.companyId);
    }

    @Test
    @Transactional
    void clientWithMultipleCompaniesSeesBothCompanies() throws Exception {
        Fixture f = fixture();
        createEmployee("emp_multi", "王五", "13800000003", f.dev.id);
        seedEmployment("emp_multi", f.companyA.id, f.dev.id, true, 0, "A", "A001");
        seedEmployment("emp_multi", f.companyB.id, f.deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_multi", f.dev.id);
        seedRelationships("emp_multi", f.deptB.id);
        systemConfigService.setClientVisibility(SystemConfigEntity.VISIBILITY_OWN_COMPANY);

        bindClient("emp_multi");
        List<OrganizationPojo> roots = organizations(service.queryRootOrganization());
        assertEquals(2, roots.size());

        EmployeePojo detail = employeeDetail("emp_multi");
        assertEquals(f.companyA.id, detail.companyId);
    }

    @Test
    @Transactional
    void externalClientWithoutEmploymentSeesNothingInOwnCompanyMode() throws Exception {
        Fixture f = fixture();
        systemConfigService.setClientVisibility(SystemConfigEntity.VISIBILITY_OWN_COMPANY);

        bindClient("external_without_employment");
        assertTrue(organizations(service.queryRootOrganization()).isEmpty());
        assertNoRight(service.queryOrganizationEx(f.companyA.id));
        PageResponse<EmployeePojo> search = (PageResponse<EmployeePojo>)
                service.searchEmployee("", 0, false, 0, 20).getResult();
        assertEquals(0, search.totalCount);
    }

    // ------------------------------------------------------------------ 通讯录版本号

    @Test
    @Transactional
    void organizationWritesBumpClientOrgVersion() throws Exception {
        Fixture f = fixture();
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", f.companyA.id);
        bindAdmin("company_admin", true);

        long before = systemConfigService.getOrgVersion();
        OrganizationPojo create = new OrganizationPojo();
        create.name = "版本号部门";
        create.parentId = f.dev.id;
        assertOk(service.createOrganization(create));
        assertTrue(systemConfigService.getOrgVersion() > before);
    }

    // ------------------------------------------------------------------ helpers

    private OrganizationPojo organizationPojo(OrganizationEntity entity) {
        OrganizationPojo pojo = new OrganizationPojo();
        pojo.id = entity.id;
        pojo.parentId = entity.parentId;
        pojo.name = entity.name;
        pojo.sort = entity.sort;
        pojo.companyId = entity.companyId;
        pojo.orgType = entity.orgType;
        pojo.status = entity.status;
        return pojo;
    }

    private void saveExecutive(String employeeId, int companyId) {
        ExecutiveEntity entity = new ExecutiveEntity();
        entity.employeeId = employeeId;
        entity.companyId = companyId;
        entity.createdAt = System.currentTimeMillis();
        executiveRepository.save(entity);
    }

    private void saveLog(String operation, int companyId, String targetType, String targetId, boolean success) {
        OperationLogEntity entity = new OperationLogEntity();
        entity.userId = "tester";
        entity.operation = operation;
        entity.operationDesc = companyId == 0 ? "平台操作" : "公司:" + companyId;
        entity.result = success ? 0 : 1;
        entity.timestamp = System.currentTimeMillis();
        entity.companyId = companyId;
        entity.targetType = targetType;
        entity.targetId = targetId;
        operationLogEntityRepository.save(entity);
    }

    private ImportJobEntity saveImportJob(String operator) {
        ImportJobEntity entity = new ImportJobEntity();
        entity.jobId = "job-" + operator + "-" + System.nanoTime();
        entity.status = "SUCCESS";
        entity.operatorAccount = operator;
        entity.createDt = System.currentTimeMillis();
        entity.updateDt = entity.createDt;
        return importJobRepository.save(entity);
    }
}
