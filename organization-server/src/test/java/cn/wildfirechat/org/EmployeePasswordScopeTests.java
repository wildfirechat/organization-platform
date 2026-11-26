package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.EmploymentDeptEntity;
import cn.wildfirechat.org.jpa.OrganizationEntity;
import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.secondary.jpa.UserPasswordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 修改员工密码的范围规则：
 * - 员工所有任职都在当前管理员范围（公司或部门范围）内 → 可以改；
 * - 任意一条任职超出范围 → 拒绝，并提示由超级管理员修改；
 * - 超级管理员不受限制。
 */
@Transactional
class EmployeePasswordScopeTests extends H2IntegrationTestSupport {

    @Autowired
    @Qualifier("secondaryDataSource")
    private DataSource secondaryDataSource;
    @Autowired
    private UserPasswordRepository userPasswordRepository;

    @BeforeEach
    void ensurePasswordTable() {
        // secondary 数据源在生产上是 im-app_server 库，测试里 hbm2ddl=none，需要手工建表
        JdbcTemplate jdbcTemplate = new JdbcTemplate(secondaryDataSource);
        jdbcTemplate.execute("create table if not exists user_password ("
                + "user_id varchar(128) primary key,"
                + "password varchar(128),"
                + "salt varchar(128),"
                + "reset_code varchar(128),"
                + "reset_code_time bigint,"
                + "try_count int,"
                + "last_try_time bigint)");
        jdbcTemplate.update("delete from user_password");
    }

    private void loginCompanyAdmin(String account, int... companyIds) {
        createAdminUser(account, User.ROLE_ADMIN, 0);
        for (int companyId : companyIds) {
            grantScope(account, companyId);
        }
        bindAdmin(account, true);
    }

    private void seedEmployeeInTwoCompanies(String employeeId, OrganizationEntity companyA, OrganizationEntity deptA,
                                            OrganizationEntity companyB, OrganizationEntity deptB) {
        createEmployee(employeeId, "多公司员工", "1390000200" + Math.abs(employeeId.hashCode() % 10), deptA.id);
        seedEmployment(employeeId, companyA.id, deptA.id, true, 0, "A", "A001");
        seedEmployment(employeeId, companyB.id, deptB.id, true, 0, "B", "B001");
        seedRelationships(employeeId, deptA.id);
    }

    @Test
    void multiCompanyEmployeeCanBeUpdatedWhenAllCompaniesManaged() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);
        seedEmployeeInTwoCompanies("emp_all_managed", companyA, deptA, companyB, deptB);
        loginCompanyAdmin("admin_all", companyA.id, companyB.id);

        RestResult result = service.updateEmployeePassword("emp_all_managed", "123456");
        assertEquals(0, result.getCode(), () -> result.getMessage());
        assertTrue(userPasswordRepository.findById("emp_all_managed").isPresent());
    }

    @Test
    void multiCompanyEmployeeRejectedWhenAnyCompanyOutOfScope() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);
        seedEmployeeInTwoCompanies("emp_partial_managed", companyA, deptA, companyB, deptB);
        loginCompanyAdmin("admin_partial", companyA.id);

        RestResult result = service.updateEmployeePassword("emp_partial_managed", "123456");
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code, result.getCode());
        assertTrue(String.valueOf(result.getMessage()).contains("超级管理员"), String.valueOf(result.getMessage()));
        assertFalse(userPasswordRepository.findById("emp_partial_managed").isPresent());
    }

    @Test
    void departmentAdminCanUpdateSingleDepartmentEmployee() throws Exception {
        OrganizationEntity company = createCompany("公司");
        OrganizationEntity dept = createDepartment("部门", company.id);
        createEmployee("emp_dept", "部门员工", "13900003001", dept.id);
        seedEmployment("emp_dept", company.id, dept.id, true, 0, "员工", "D001");
        seedRelationships("emp_dept", dept.id);

        createAdminUser("dept_admin_pwd", User.ROLE_ADMIN, 0);
        grantScope("dept_admin_pwd", dept.id);
        bindAdmin("dept_admin_pwd", true);

        RestResult result = service.updateEmployeePassword("emp_dept", "123456");
        assertEquals(0, result.getCode(), () -> result.getMessage());
    }

    @Test
    void superAdminCanUpdateMultiCompanyEmployeePassword() throws Exception {
        OrganizationEntity companyA = createCompany("A公司");
        OrganizationEntity deptA = createDepartment("A部门", companyA.id);
        OrganizationEntity companyB = createCompany("B公司");
        OrganizationEntity deptB = createDepartment("B部门", companyB.id);
        seedEmployeeInTwoCompanies("emp_super_pwd", companyA, deptA, companyB, deptB);

        createAdminUser("super_pwd", User.ROLE_SUPER_ADMIN, 0);
        bindAdmin("super_pwd", true);
        RestResult result = service.updateEmployeePassword("emp_super_pwd", "123456");
        assertEquals(0, result.getCode(), () -> result.getMessage());
    }
}
