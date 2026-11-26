package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.pojo.OrganizationDeleteInfoPojo;
import cn.wildfirechat.org.pojo.PageResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 删除组织守卫 + 未分配员工 的 H2 集成测试。
 *
 * <p>覆盖：
 * <ul>
 *   <li>公司有直属员工：禁止删除，返回明确提示，数据不变；</li>
 *   <li>空公司：可以删除；</li>
 *   <li>部门有员工：员工上移到父部门；</li>
 *   <li>多部门员工：只删除被删部门关系，其它部门保留（回归修复）；</li>
 *   <li>部门有下级部门：拒绝；</li>
 *   <li>历史悬挂关系/员工：进入“未分配员工”列表，可通过变更部门修复；</li>
 *   <li>孤儿员工可以正常删除（不再因悬挂组织报 500）；</li>
 *   <li>删除组织时兜底清理悬挂关系。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.hikari.jdbc-url=jdbc:h2:mem:org_delete_guard;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.hikari.username=sa",
        "spring.datasource.hikari.password=",
        "spring.datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.datasource.hikari.maximum-pool-size=4",
        "spring.secondary-datasource.hikari.jdbc-url=jdbc:h2:mem:org_delete_guard_secondary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.secondary-datasource.hikari.username=sa",
        "spring.secondary-datasource.hikari.password=",
        "spring.secondary-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.im-datasource.hikari.jdbc-url=jdbc:h2:mem:org_delete_guard_im;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.im-datasource.hikari.username=sa",
        "spring.im-datasource.hikari.password=",
        "spring.im-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect.storage_engine=",
        "spring.jpa.show-sql=false",
        "spring.sql.init.mode=never",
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
class OrganizationDeleteAndUnassignedTests {

    @Autowired
    private Service service;
    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;

    @BeforeEach
    void clean() {
        relationshipEntityRepository.deleteAll();
        employeeEntityRepository.deleteAll();
        organizationEntityRepository.deleteAll();
    }

    // ------------------------------------------------------------------ 测试夹具

    private OrganizationEntity org(String name, int parentId) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = parentId;
        entity.createDt = now;
        entity.updateDt = now;
        return organizationEntityRepository.save(entity);
    }

    private EmployeeEntity employee(String employeeId, String name) {
        long now = System.currentTimeMillis();
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = employeeId;
        employee.name = name;
        employee.mobile = "139" + Math.abs(employeeId.hashCode() % 100000000);
        employee.createDt = now;
        employee.updateDt = now;
        return employeeEntityRepository.save(employee);
    }

    private RelationshipEntity relationship(String employeeId, int orgId, int depth, int parentId, boolean bottom) {
        long now = System.currentTimeMillis();
        RelationshipEntity relationship = new RelationshipEntity();
        relationship.employeeId = employeeId;
        relationship.organizationId = orgId;
        relationship.depth = depth;
        relationship.parentOrganizationId = parentId;
        relationship.bottom = bottom;
        relationship.createDt = now;
        relationship.updateDt = now;
        return relationshipEntityRepository.save(relationship);
    }

    /** 员工只属于一个部门：dept 的 bottom 行 + 祖先行 */
    private void seedEmployeeInDepartment(String employeeId, OrganizationEntity company, OrganizationEntity dept) {
        employee(employeeId, "员工" + employeeId);
        relationship(employeeId, company.id, 0, 0, false);
        relationship(employeeId, dept.id, 1, company.id, true);
        EmployeeEntity entity = employeeEntityRepository.findById(employeeId).orElseThrow(IllegalStateException::new);
        entity.organizationId = dept.id;
        employeeEntityRepository.save(entity);
    }

    private List<Integer> bottomOrgIds(String employeeId) {
        List<Integer> result = new java.util.ArrayList<>();
        for (RelationshipEntity relationship : relationshipEntityRepository.getEmployeeRelationships(employeeId)) {
            if (relationship.bottom) {
                result.add(relationship.organizationId);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ 公司删除

    @Test
    @Transactional
    void deleteCompanyWithEmployeesIsRejected() throws Exception {
        OrganizationEntity company = org("公司", 0);
        seedEmployeeInDepartment("emp1", company, company);

        RestResult result = service.deleteOrganization(company.id);
        assertEquals(RestResult.RestCode.ERROR_ORGANIZATION_HAS_EMPLOYEES.code, result.getCode());
        assertTrue(String.valueOf(result.getResult()).contains("员工"),
                "提示里应说明还有员工：" + result.getResult());
        // 数据必须保持不变
        assertTrue(organizationEntityRepository.findById(company.id).isPresent());
        assertTrue(employeeEntityRepository.findById("emp1").isPresent());
    }

    @Test
    @Transactional
    void deleteEmptyCompanySucceeds() throws Exception {
        OrganizationEntity company = org("空公司", 0);
        RestResult result = service.deleteOrganization(company.id);
        assertEquals(0, result.getCode());
        assertFalse(organizationEntityRepository.findById(company.id).isPresent());
    }

    @Test
    @Transactional
    void deleteCompanyWithChildrenIsRejected() throws Exception {
        OrganizationEntity company = org("公司", 0);
        org("部门", company.id);
        RestResult result = service.deleteOrganization(company.id);
        assertEquals(RestResult.RestCode.ERROR_OGR_CHILD_NOT_EMPTY.code, result.getCode());
    }

    // ------------------------------------------------------------------ 部门删除

    @Test
    @Transactional
    void deleteDepartmentMovesOnlyEmployeeToParent() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity dept = org("研发部", company.id);
        seedEmployeeInDepartment("emp1", company, dept);

        RestResult result = service.deleteOrganization(dept.id);
        assertEquals(0, result.getCode(), () -> "删除部门应成功：" + result.getMessage());
        assertFalse(organizationEntityRepository.findById(dept.id).isPresent());
        EmployeeEntity employee = employeeEntityRepository.findById("emp1").orElseThrow(IllegalStateException::new);
        assertEquals(company.id, employee.organizationId, "唯一部门被删时应上移到父部门");
        assertEquals(Collections.singletonList(company.id), bottomOrgIds("emp1"));
    }

    @Test
    @Transactional
    void deleteDepartmentKeepsEmployeesOtherDepartmentMembership() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity deptA = org("A部门", company.id);
        OrganizationEntity deptB = org("B部门", company.id);
        employee("emp_multi", "多部门员工");
        relationship("emp_multi", company.id, 0, 0, false);
        relationship("emp_multi", deptA.id, 1, company.id, true);
        relationship("emp_multi", deptB.id, 1, company.id, true);
        EmployeeEntity entity = employeeEntityRepository.findById("emp_multi").orElseThrow(IllegalStateException::new);
        entity.organizationId = deptA.id;
        employeeEntityRepository.save(entity);

        RestResult result = service.deleteOrganization(deptA.id);
        assertEquals(0, result.getCode(), () -> "删除部门应成功：" + result.getMessage());

        List<Integer> bottoms = bottomOrgIds("emp_multi");
        assertEquals(Collections.singletonList(deptB.id), bottoms,
                "只应删除被删部门的关系，其它部门任职必须保留");
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("emp_multi").stream()
                .noneMatch(r -> r.organizationId == deptA.id));
    }

    @Test
    @Transactional
    void deleteDepartmentCleansDanglingRelationships() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity dept = org("研发部", company.id);
        // 制造一条指向不存在组织的悬挂关系
        relationship("ghost_emp", 987654, 1, company.id, true);

        RestResult result = service.deleteOrganization(dept.id);
        assertEquals(0, result.getCode());
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("ghost_emp").isEmpty(),
                "删除组织时应兜底清理悬挂关系");
    }

    // ------------------------------------------------------------------ 删除前检查

    @Test
    @Transactional
    void deleteInfoReportsCountsAndPolicy() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity dept = org("研发部", company.id);
        OrganizationEntity child = org("子部门", dept.id);
        seedEmployeeInDepartment("emp1", company, dept);

        OrganizationDeleteInfoPojo companyInfo = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(company.id).getResult();
        assertFalse(companyInfo.canDelete);
        assertEquals(1, companyInfo.childCount);

        OrganizationDeleteInfoPojo deptInfo = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(dept.id).getResult();
        assertFalse(deptInfo.canDelete, "有下级部门不能删除");
        assertEquals(1, deptInfo.childCount);
        assertEquals(1, deptInfo.employeeCount);

        // 删掉子部门后再检查：部门有员工可以删，但要把员工上移
        organizationEntityRepository.deleteById(child.id);
        OrganizationDeleteInfoPojo deptInfo2 = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(dept.id).getResult();
        assertTrue(deptInfo2.canDelete);
        assertEquals(1, deptInfo2.employeeCount);
        assertEquals("该部门下 1 名员工将移动到上级部门「公司」，是否继续？", deptInfo2.message);
    }

    @Test
    @Transactional
    void deleteInfoDistinguishesEmployeesMovedUpAndKeptInOtherDepartments() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity deptA = org("A部门", company.id);
        OrganizationEntity deptB = org("B部门", company.id);

        seedEmployeeInDepartment("emp_only", company, deptA);
        employee("emp_multi", "多部门员工");
        relationship("emp_multi", company.id, 0, 0, false);
        relationship("emp_multi", deptA.id, 1, company.id, true);
        relationship("emp_multi", deptB.id, 1, company.id, true);
        EmployeeEntity multi = employeeEntityRepository.findById("emp_multi").orElseThrow(IllegalStateException::new);
        multi.organizationId = deptA.id;
        employeeEntityRepository.save(multi);

        OrganizationDeleteInfoPojo info = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(deptA.id).getResult();
        assertEquals(2, info.employeeCount);
        assertEquals(1, info.moveToParentCount, "只有 emp_only 需要移动到上级部门");
        assertEquals(1, info.keepOtherDepartmentCount, "emp_multi 只移除本部门、保留 B 部门");
        assertEquals("该部门下共 2 名员工：其中 1 名将移动到上级部门「公司」；"
                        + "另外 1 名同时属于其它部门，仅移出本部门（保留其它部门任职），是否继续？",
                info.message);

        RestResult result = service.deleteOrganization(deptA.id);
        assertEquals(0, result.getCode());
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> payload = (java.util.Map<String, Object>) result.getResult();
        assertEquals(1, payload.get("movedToParent"));
        assertEquals(1, payload.get("keptOtherDepartments"));

        assertEquals(company.id, employeeEntityRepository.findById("emp_only").get().organizationId);
        assertEquals(Collections.singletonList(deptB.id), bottomOrgIds("emp_multi"));
        assertEquals(deptB.id, employeeEntityRepository.findById("emp_multi").get().organizationId);
    }

    @Test
    @Transactional
    void deleteInfoForOnlyMultiDepartmentEmployeesDoesNotMentionMovingUp() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity deptA = org("A部门", company.id);
        OrganizationEntity deptB = org("B部门", company.id);
        employee("emp_multi2", "多部门员工2");
        relationship("emp_multi2", company.id, 0, 0, false);
        relationship("emp_multi2", deptA.id, 1, company.id, true);
        relationship("emp_multi2", deptB.id, 1, company.id, true);
        EmployeeEntity multi = employeeEntityRepository.findById("emp_multi2").orElseThrow(IllegalStateException::new);
        multi.organizationId = deptA.id;
        employeeEntityRepository.save(multi);

        OrganizationDeleteInfoPojo info = (OrganizationDeleteInfoPojo)
                service.queryOrganizationDeleteInfo(deptA.id).getResult();
        assertEquals(1, info.employeeCount);
        assertEquals(0, info.moveToParentCount);
        assertEquals(1, info.keepOtherDepartmentCount);
        assertFalse(info.message.contains("移动到上级部门"), info.message);
        assertEquals("该部门下 1 名员工同时属于其它部门，删除后仅移出本部门（保留其它部门任职），是否继续？",
                info.message);
    }

    // ------------------------------------------------------------------ 未分配员工

    @Test
    @Transactional
    void unassignedEmployeesAreListedAndCanBeAssigned() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity dept = org("研发部", company.id);
        seedEmployeeInDepartment("emp_orphan", company, dept);

        // 模拟历史删除组织：只删组织行，留下悬挂关系
        organizationEntityRepository.deleteById(dept.id);
        relationshipEntityRepository.deleteAll(relationshipEntityRepository.getEmployeeRelationships("emp_orphan")
                .stream().filter(r -> r.organizationId == company.id).collect(java.util.stream.Collectors.toList()));

        PageResponse<EmployeePojo> unassigned = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(1, unassigned.totalCount);
        assertEquals("emp_orphan", unassigned.contents.get(0).employeeId);

        // 重新分配到一个新部门：moveEmployee 会重建关系并清掉悬挂关系
        OrganizationEntity newDept = org("新部门", company.id);
        RestResult moved = service.moveEmployee("emp_orphan", Collections.singletonList(newDept.id));
        assertEquals(0, moved.getCode(), () -> "重新分配失败：" + moved.getMessage());

        PageResponse<EmployeePojo> afterAssign = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(0, afterAssign.totalCount);
        assertEquals(Collections.singletonList(newDept.id), bottomOrgIds("emp_orphan"));
        assertEquals(newDept.id, employeeEntityRepository.findById("emp_orphan").get().organizationId);
    }

    @Test
    @Transactional
    void employeeWithDanglingOrganizationCanBeDeleted() throws Exception {
        employee("emp_ghost", "孤儿员工");
        relationship("emp_ghost", 987655, 1, 0, true);
        EmployeeEntity entity = employeeEntityRepository.findById("emp_ghost").orElseThrow(IllegalStateException::new);
        entity.organizationId = 987655;
        employeeEntityRepository.save(entity);

        RestResult result = service.deleteEmployee("emp_ghost", false);
        assertEquals(0, result.getCode(), () -> "孤儿员工删除不应报错：" + result.getMessage());
        assertFalse(employeeEntityRepository.findById("emp_ghost").isPresent());
        assertTrue(relationshipEntityRepository.getEmployeeRelationships("emp_ghost").isEmpty());
    }

    @Test
    @Transactional
    void unassignedCountIsZeroWhenAllEmployeesAreAssigned() throws Exception {
        OrganizationEntity company = org("公司", 0);
        OrganizationEntity dept = org("研发部", company.id);
        seedEmployeeInDepartment("emp1", company, dept);
        PageResponse<EmployeePojo> unassigned = (PageResponse<EmployeePojo>)
                service.queryUnassignedEmployees(0, 20).getResult();
        assertEquals(0, unassigned.totalCount);
    }
}
