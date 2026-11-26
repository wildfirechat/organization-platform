package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.pojo.OrganizationDeleteInfoPojo;
import cn.wildfirechat.org.pojo.PageResponse;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 删除组织检查 + 未分配员工（多公司分支语义）。
 *
 * <p>多公司分支删除部门不再是“把员工搬到父部门”：普通管理员有成员直接拒绝，
 * 超级管理员逐个移出部门（没有其它任职时按离职规则处理）。
 */
@Transactional
class OrganizationDeleteAndUnassignedTests extends H2IntegrationTestSupport {

    private static final String SUPER = "root_super";

    private void loginSuper() {
        createAdminUser(SUPER, User.ROLE_SUPER_ADMIN, 0);
        bindAdmin(SUPER, true);
    }

    private void loginCompanyAdmin(int companyId) {
        createAdminUser("company_admin", User.ROLE_ADMIN, 0);
        grantScope("company_admin", companyId);
        bindAdmin("company_admin", true);
    }

    // ------------------------------------------------------------------ 公司删除守卫

    @Test
    void deleteCompanyWithEmployeesIsRejected() throws Exception {
        OrganizationEntity company = createCompany("删除守卫公司");
        EmployeeEntity employee = createEmployee("emp_company", "直属员工", "13900001001", company.id);
        seedEmployment("emp_company", company.id, company.id, true, 0, "员工", "C001");
        seedRelationships("emp_company", company.id);
        loginSuper();

        RestResult result = service.deleteOrganization(company.id);
        assertEquals(RestResult.RestCode.ERROR_ORGANIZATION_HAS_EMPLOYEES.code, result.getCode());
        assertTrue(String.valueOf(result.getResult()).contains("员工"), String.valueOf(result.getResult()));
        assertTrue(organizationEntityRepository.findById(company.id).isPresent());
        assertTrue(employeeEntityRepository.findById(employee.employeeId).isPresent());
    }

    @Test
    void deleteEmptyCompanySucceeds() throws Exception {
        OrganizationEntity company = createCompany("空公司");
        loginSuper();
        RestResult result = service.deleteOrganization(company.id);
        assertEquals(0, result.getCode(), () -> result.getMessage());
        assertFalse(organizationEntityRepository.findById(company.id).isPresent());
    }

    @Test
    void deleteCompanyWithChildrenIsRejected() throws Exception {
        OrganizationEntity company = createCompany("有部门公司");
        createDepartment("部门", company.id);
        loginSuper();
        RestResult result = service.deleteOrganization(company.id);
        assertEquals(RestResult.RestCode.ERROR_OGR_CHILD_NOT_EMPTY.code, result.getCode());
    }

    @Test
    void companyAdminCannotDeleteCompany() throws Exception {
        OrganizationEntity company = createCompany("公司");
        loginCompanyAdmin(company.id);
        RestResult result = service.deleteOrganization(company.id);
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, result.getCode());
    }

    // ------------------------------------------------------------------ 部门删除提示与员工去向

    @Test
    void deleteInfoForCompanyWithEmployeesIsBlocked() throws Exception {
        OrganizationEntity company = createCompany("公司");
        createEmployee("emp1", "员工1", "13900001002", company.id);
        seedEmployment("emp1", company.id, company.id, true, 0, "员工", "C001");
        seedRelationships("emp1", company.id);
        loginSuper();

        OrganizationDeleteInfoPojo info = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(company.id).getResult();
        assertFalse(info.canDelete);
        assertEquals(1, info.employeeCount);
        assertTrue(info.message.contains("不能删除"), info.message);
    }

    @Test
    void deleteInfoForDepartmentDistinguishesEmployeeDestinations() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity deptA2 = createDepartment("A部门2", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);

        createEmployee("emp_multi_dept", "同公司多部门", "13900001003", deptA.id);
        seedEmployment("emp_multi_dept", companyA.id, deptA.id, true, 0, "A", "A001");
        seedEmployment("emp_multi_dept", companyA.id, deptA2.id, false, 1, "A", "A002");
        seedRelationships("emp_multi_dept", deptA.id);

        createEmployee("emp_other_company", "跨公司", "13900001004", deptA.id);
        seedEmployment("emp_other_company", companyA.id, deptA.id, true, 0, "A", "A003");
        seedEmployment("emp_other_company", companyB.id, deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_other_company", deptA.id);

        createEmployee("emp_only", "唯一任职", "13900001005", deptA.id);
        seedEmployment("emp_only", companyA.id, deptA.id, true, 0, "A", "A004");
        seedRelationships("emp_only", deptA.id);

        loginSuper();
        OrganizationDeleteInfoPojo info = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(deptA.id).getResult();
        assertTrue(info.canDelete);
        assertEquals(3, info.employeeCount);
        assertEquals(1, info.keepOtherDepartmentCount);
        // emp_other_company / emp_only 在本公司没有其它部门 -> 移动到上级部门
        assertEquals(2, info.moveToParentCount);
        assertTrue(info.message.contains("移动到上级部门"), info.message);
        assertTrue(info.message.contains("仅移出本部门（保留其它部门任职）"), info.message);
    }

    @Test
    void companyAdminCanDeleteDepartmentWithMembersMovingThemToParent() throws Exception {
        OrganizationEntity company = createCompany("公司");
        OrganizationEntity dept = createDepartment("部门", company.id);
        createEmployee("emp1", "员工1", "13900001006", dept.id);
        seedEmployment("emp1", company.id, dept.id, true, 0, "员工", "C001");
        seedRelationships("emp1", dept.id);
        loginCompanyAdmin(company.id);

        OrganizationDeleteInfoPojo info = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(dept.id).getResult();
        assertTrue(info.canDelete);
        assertEquals(1, info.moveToParentCount);
        assertEquals(0, info.keepOtherDepartmentCount);
        assertTrue(info.message.contains("移动到上级部门"), info.message);

        RestResult result = service.deleteOrganization(dept.id);
        assertEquals(0, result.getCode(), () -> String.valueOf(result.getResult()));
        assertFalse(organizationEntityRepository.findById(dept.id).isPresent());
        // 员工仍然在职，只是部门变成上级部门（公司）
        assertEquals(EmploymentEntity.STATUS_ACTIVE,
                employmentRepository.findByEmployeeIdAndCompanyId("emp1", company.id).get().status);
        assertTrue(employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("emp1", company.id, EmploymentDeptEntity.STATUS_ACTIVE)
                .stream().anyMatch(d -> d.departmentId == company.id));
    }

    @Test
    void deletingDepartmentMovesCrossCompanyEmployeeToParentWithinSameCompany() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity dept = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);

        createEmployee("emp_multi_company", "跨公司员工", "13900001007", dept.id);
        seedEmployment("emp_multi_company", companyA.id, dept.id, true, 0, "A", "A001");
        seedEmployment("emp_multi_company", companyB.id, deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_multi_company", dept.id);

        loginSuper();
        RestResult result = service.deleteOrganization(dept.id);
        assertEquals(0, result.getCode(), () -> String.valueOf(result.getResult()));
        assertFalse(organizationEntityRepository.findById(dept.id).isPresent());
        // 两家公司任职都保留；A 公司内部移动到上级部门（公司节点）
        assertEquals(EmploymentEntity.STATUS_ACTIVE,
                employmentRepository.findByEmployeeIdAndCompanyId("emp_multi_company", companyA.id).get().status);
        assertEquals(EmploymentEntity.STATUS_ACTIVE,
                employmentRepository.findByEmployeeIdAndCompanyId("emp_multi_company", companyB.id).get().status);
        assertTrue(employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("emp_multi_company", companyA.id, EmploymentDeptEntity.STATUS_ACTIVE)
                .stream().anyMatch(d -> d.departmentId == companyA.id));
    }

    @Test
    void deletingOrganizationCleansDanglingRelationships() throws Exception {
        OrganizationEntity company = createCompany("公司");
        OrganizationEntity dept = createDepartment("部门", company.id);
        long now = System.currentTimeMillis();
        RelationshipEntity dangling = new RelationshipEntity();
        dangling.employeeId = "ghost_emp";
        dangling.organizationId = 987654;
        dangling.depth = 1;
        dangling.bottom = true;
        dangling.createDt = now;
        dangling.updateDt = now;
        relationshipEntityRepository.save(dangling);

        loginSuper();
        RestResult result = service.deleteOrganization(dept.id);
        assertEquals(0, result.getCode());
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("ghost_emp").isEmpty());
    }

    // ------------------------------------------------------------------ 未分配员工

    @Test
    void unassignedEmployeesAreListedAndCanBeAssigned() throws Exception {
        OrganizationEntity company = createCompany("公司");
        OrganizationEntity dept = createDepartment("部门", company.id);

        createEmployee("emp_orphan", "未分配员工", "13900001008", 987655);
        long now = System.currentTimeMillis();
        RelationshipEntity dangling = new RelationshipEntity();
        dangling.employeeId = "emp_orphan";
        dangling.organizationId = 987655;
        dangling.depth = 1;
        dangling.bottom = true;
        dangling.createDt = now;
        dangling.updateDt = now;
        relationshipEntityRepository.save(dangling);

        loginSuper();
        PageResponse<EmployeePojo> before = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(1, before.totalCount);
        assertEquals("emp_orphan", before.contents.get(0).employeeId);

        EmployeePojo assign = new EmployeePojo();
        assign.employeeId = "emp_orphan";
        assign.organizationId = dept.id;
        RestResult created = service.createEmployee(assign);
        assertEquals(0, created.getCode(), () -> String.valueOf(created.getResult()));

        PageResponse<EmployeePojo> after = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(0, after.totalCount);
        assertTrue(employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus("emp_orphan", company.id, EmploymentDeptEntity.STATUS_ACTIVE)
                .stream().anyMatch(d -> d.departmentId == dept.id));
    }

    @Test
    void employeeWithDanglingOrganizationCanBeDeletedBySuperAdmin() throws Exception {
        createEmployee("emp_ghost", "孤儿员工", "13900001009", 987656);
        long now = System.currentTimeMillis();
        RelationshipEntity dangling = new RelationshipEntity();
        dangling.employeeId = "emp_ghost";
        dangling.organizationId = 987656;
        dangling.depth = 1;
        dangling.bottom = true;
        dangling.createDt = now;
        dangling.updateDt = now;
        relationshipEntityRepository.save(dangling);

        loginSuper();
        RestResult result = service.deleteEmployee("emp_ghost", false);
        assertEquals(0, result.getCode(), () -> result.getMessage());
        assertFalse(employeeEntityRepository.findById("emp_ghost").isPresent());
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("emp_ghost").isEmpty());
    }

    @Test
    void unassignedCountIsZeroWhenAllEmployeesAreAssigned() throws Exception {
        OrganizationEntity company = createCompany("公司");
        OrganizationEntity dept = createDepartment("部门", company.id);
        createEmployee("emp1", "员工1", "13900001010", dept.id);
        seedEmployment("emp1", company.id, dept.id, true, 0, "员工", "C001");
        seedRelationships("emp1", dept.id);

        loginSuper();
        PageResponse<EmployeePojo> unassigned = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(0, unassigned.totalCount);
    }

    @Test
    void unassignedEmployeesSupportPagination() throws Exception {
        for (int i = 0; i < 3; i++) {
            String employeeId = "emp_unassigned_" + i;
            createEmployee(employeeId, "未分配" + i, "13900001100" + i, 987657);
            long now = System.currentTimeMillis();
            RelationshipEntity dangling = new RelationshipEntity();
            dangling.employeeId = employeeId;
            dangling.organizationId = 987657;
            dangling.depth = 1;
            dangling.bottom = true;
            dangling.createDt = now;
            dangling.updateDt = now;
            relationshipEntityRepository.save(dangling);
        }
        loginSuper();

        PageResponse<EmployeePojo> page0 = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 2).getResult();
        assertEquals(3, page0.totalCount);
        assertEquals(2, page0.contents.size());

        PageResponse<EmployeePojo> page1 = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(1, 2).getResult();
        assertEquals(1, page1.contents.size());
        assertTrue(page0.contents.stream().noneMatch(a -> page1.contents.stream()
                .anyMatch(b -> a.employeeId.equals(b.employeeId))));
    }
}
