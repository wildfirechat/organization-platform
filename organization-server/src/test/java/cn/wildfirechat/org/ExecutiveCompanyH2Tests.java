package cn.wildfirechat.org;

import cn.wildfirechat.org.assembler.EmployeeViewAssembler;
import cn.wildfirechat.org.jpa.EmployeeEntity;
import cn.wildfirechat.org.jpa.OrganizationEntity;
import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.pojo.ExecutivePojo;
import cn.wildfirechat.org.scope.ReadScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 高管按公司管理：同一员工可以在 A 公司是高管、B 公司不是。 */
@Transactional
class ExecutiveCompanyH2Tests extends H2IntegrationTestSupport {

    @Autowired
    private EmployeeViewAssembler employeeViewAssembler;

    private void loginSuper() {
        createAdminUser("super_exec", User.ROLE_SUPER_ADMIN, 0);
        bindAdmin("super_exec", true);
    }

    @Test
    void executiveIsScopedByCompanyAndEmployeeFlagFollowsCompany() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);
        createEmployee("emp_exec", "多公司高管", "13900004001", deptA.id);
        seedEmployment("emp_exec", companyA.id, deptA.id, true, 0, "A", "A001");
        seedEmployment("emp_exec", companyB.id, deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_exec", deptA.id);
        seedRelationships("emp_exec", deptB.id);
        loginSuper();

        RestResult added = service.addExecutives(companyA.id, Collections.singletonList("emp_exec"));
        assertEquals(0, added.getCode(), () -> added.getMessage());

        @SuppressWarnings("unchecked")
        List<ExecutivePojo> listA = (List<ExecutivePojo>) service.listExecutives(companyA.id).getResult();
        assertEquals(1, listA.size());
        assertEquals("emp_exec", listA.get(0).employeeId);

        @SuppressWarnings("unchecked")
        List<ExecutivePojo> listB = (List<ExecutivePojo>) service.listExecutives(companyB.id).getResult();
        assertTrue(listB.isEmpty(), "同一员工在B公司不应显示为高管");

        // 员工视图：按公司上下文返回不同的 executive 标记
        EmployeeEntity employee = employeeEntityRepository.findById("emp_exec").orElseThrow(IllegalStateException::new);
        assertTrue(employeeViewAssembler.assemble(employee, ReadScope.all(), companyA.id).executive);
        assertFalse(employeeViewAssembler.assemble(employee, ReadScope.all(), companyB.id).executive);

        // 移除 A 公司高管后，A 公司也不再有标记
        assertEquals(0, service.deleteExecutive(companyA.id, "emp_exec").getCode());
        @SuppressWarnings("unchecked")
        List<ExecutivePojo> after = (List<ExecutivePojo>) service.listExecutives(companyA.id).getResult();
        assertTrue(after.isEmpty());
    }

    @Test
    void companyAdminCanManageOwnCompanyExecutivesOnly() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);
        createEmployee("emp_a", "A员工", "13900004002", deptA.id);
        seedEmployment("emp_a", companyA.id, deptA.id, true, 0, "A", "A001");
        seedRelationships("emp_a", deptA.id);
        createEmployee("emp_b", "B员工", "13900004003", deptB.id);
        seedEmployment("emp_b", companyB.id, deptB.id, true, 0, "B", "B001");
        seedRelationships("emp_b", deptB.id);

        createAdminUser("company_admin_exec", User.ROLE_ADMIN, 0);
        grantScope("company_admin_exec", companyA.id);
        bindAdmin("company_admin_exec", true);

        assertEquals(0, service.addExecutives(companyA.id, Collections.singletonList("emp_a")).getCode());
        // 不能管理其它公司高管
        RestResult denied = service.addExecutives(companyB.id, Collections.singletonList("emp_b"));
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, denied.getCode());
        // 不属于该公司的员工不能设为该公司高管
        RestResult notInCompany = service.addExecutives(companyA.id, Collections.singletonList("emp_b"));
        assertNotEquals(0, notInCompany.getCode());
    }
}
