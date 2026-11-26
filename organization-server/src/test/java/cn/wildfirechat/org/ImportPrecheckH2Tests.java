package cn.wildfirechat.org;

import cn.wildfirechat.org.importer.ImportPrecheck;
import cn.wildfirechat.org.importer.PrecheckResult;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.io.FileOutputStream;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 导入整文件预检测试（H2 集成）：覆盖字段校验、文件内部一致性、数据库一致性、管理范围与根公司创建限制。
 *
 * <p>不测试执行阶段（会调用 IM 服务）；执行逻辑由编译期类型与人工联调覆盖。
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
class ImportPrecheckH2Tests {

    private static final String[] HEADERS = {
            "用户ID", "姓名", "手机号", "邮箱", "部门", "工号", "性别（男/女）", "城市",
            "人员类型", "部门负责人（是/否）", "工位", "分机号", "入职时间", "职务", "级别", "登录密码"
    };

    @Autowired
    private ImportPrecheck importPrecheck;
    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AdminScopeRepository adminScopeRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private ScopeService scopeService;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;

    private int company;
    private int center;
    private int dev;
    private int market;

    @BeforeEach
    void setUpTree() {
        organizationTreeCache.invalidate();
        company = createOrganization("预检测试公司", 0, 0);
        center = createOrganization("技术中心", company, 1);
        dev = createOrganization("研发部", center, 2);
        market = createOrganization("市场部", company, 1);
        organizationTreeCache.invalidate();
    }

    @Test
    @Transactional
    void validFilePassesPrecheck() throws Exception {
        File file = workbook(Collections.singletonList(row("u1", "张三", "13800000001",
                "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "不应有错误：" + describe(result));
        assertEquals(1, result.totalRows);
        assertEquals(1, result.rows.size());
        // 已存在的部门应解析为已有组织，而不是新建
        PrecheckResult.OrgPlan plan = result.organizations.get("预检测试公司/技术中心/研发部");
        assertNotNull(plan);
        assertEquals(dev, plan.existingId);
    }

    @Test
    @Transactional
    void missingRequiredFieldIsReportedWithRowNumber() throws Exception {
        File file = workbook(Collections.singletonList(row("u1", "李四", "",
                "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertFalse(result.errors.isEmpty());
        assertTrue(result.errors.stream().anyMatch(e -> e.rowNo == 3 && "手机号".equals(e.column)));
    }

    @Test
    @Transactional
    void duplicateMobileInFileIsReported() throws Exception {
        File file = workbook(Arrays.asList(
                row("u1", "张三", "13800000001", "预检测试公司/技术中心/研发部", "否"),
                row("u2", "张三2", "13800000001", "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "手机号".equals(e.column) && e.reason.contains("重复")));
    }

    @Test
    @Transactional
    void departmentAdminCannotImportIntoOutOfScopeDepartment() throws Exception {
        ScopeContext deptScope = departmentAdminScope("dev_admin", dev);
        File file = workbook(Collections.singletonList(row("u1", "王五", "13800000003",
                "预检测试公司/市场部", "否")));
        PrecheckResult result = importPrecheck.validate(file, deptScope);
        assertFalse(result.errors.isEmpty());
        // 市场部不在范围：要么不可见，要么叶子不可管理
        assertTrue(result.errors.stream().anyMatch(e -> e.reason.contains("市场部")));
    }

    @Test
    @Transactional
    void departmentAdminCannotCreateDepartmentUnderAncestor() throws Exception {
        ScopeContext deptScope = departmentAdminScope("dev_admin2", dev);
        File file = workbook(Collections.singletonList(row("u1", "王五", "13800000004",
                "预检测试公司/新中心/研发部/一组", "否")));
        PrecheckResult result = importPrecheck.validate(file, deptScope);
        assertTrue(result.errors.stream().anyMatch(e -> e.reason.contains("无权在")));
    }

    @Test
    @Transactional
    void departmentAdminCanCreateDepartmentUnderManagedScope() throws Exception {
        ScopeContext deptScope = departmentAdminScope("dev_admin3", dev);
        File file = workbook(Collections.singletonList(row("u1", "王五", "13800000005",
                "预检测试公司/技术中心/研发部/一组", "否")));
        PrecheckResult result = importPrecheck.validate(file, deptScope);
        assertTrue(result.errors.isEmpty(), () -> "不应有错误：" + describe(result));
        assertTrue(result.organizations.containsKey("预检测试公司/技术中心/研发部/一组"));
    }

    @Test
    @Transactional
    void departmentAdminCannotCreateRootCompany() throws Exception {
        ScopeContext deptScope = departmentAdminScope("dev_admin4", dev);
        File file = workbook(Collections.singletonList(row("u1", "王五", "13800000006",
                "另一家公司/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, deptScope);
        assertTrue(result.errors.stream().anyMatch(e -> e.reason.contains("不能通过导入创建公司")));
    }

    @Test
    @Transactional
    void existingEmployeeWithDifferentProfileIsRejected() throws Exception {
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = "emp_existing_1";
        employee.name = "李四";
        employee.mobile = "13800000007";
        employee.gender = 1;
        employee.createDt = System.currentTimeMillis();
        employee.updateDt = employee.createDt;
        employeeEntityRepository.save(employee);

        File file = workbook(Collections.singletonList(row("", "李四改名", "13800000007",
                "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "个人资料".equals(e.column)));
    }

    @Test
    @Transactional
    void passwordForExistingEmployeeIsSkippedWithoutError() throws Exception {
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = "emp_existing_2";
        employee.name = "赵六";
        employee.mobile = "13800000008";
        employee.gender = 1;
        employee.createDt = System.currentTimeMillis();
        employee.updateDt = employee.createDt;
        employeeEntityRepository.save(employee);

        String[] data = row("", "赵六", "13800000008", "预检测试公司/技术中心/研发部", "否");
        data[15] = "123456";
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        // 已存在人员的密码列直接跳过：不覆盖、不报错
        assertTrue(result.errors.isEmpty(), () -> describe(result));
        assertEquals("emp_existing_2", result.rows.get(0).existingEmployeeId);
    }

    @Test
    @Transactional
    void duplicateEmailInFileIsAllowed() throws Exception {
        String[] row1 = row("u1", "张三", "13800000030", "预检测试公司/技术中心/研发部", "否");
        row1[3] = "same@example.com";
        String[] row2 = row("u2", "李四", "13800000031", "预检测试公司/技术中心/研发部", "否");
        row2[3] = "same@example.com";
        File file = workbook(Arrays.asList(row1, row2));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "邮箱重复应允许：" + describe(result));
    }

    @Test
    @Transactional
    void existingEmployeeEmailMismatchIsAllowed() throws Exception {
        EmployeeEntity employee = new EmployeeEntity();
        employee.employeeId = "emp_existing_email";
        employee.name = "钱七";
        employee.mobile = "13800000032";
        employee.email = "db@example.com";
        employee.gender = 1;
        employee.createDt = System.currentTimeMillis();
        employee.updateDt = employee.createDt;
        employeeEntityRepository.save(employee);

        String[] data = row("", "钱七", "13800000032", "预检测试公司/技术中心/研发部", "否");
        data[3] = "new@example.com";
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "邮箱不参与一致性校验：" + describe(result));
        assertEquals("emp_existing_email", result.rows.get(0).existingEmployeeId);
    }

    @Test
    @Transactional
    void wrongHeaderIsRejected() throws Exception {
        String[] headers = HEADERS.clone();
        headers[1] = "错误列名";
        File file = workbookWithHeaders(headers, Collections.singletonList(
                row("u1", "张三", "13800000009", "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "表头".equals(e.column)));
        // 表头错误应直接结束，不再逐行解析（避免 10W 行全部产生重复错误）
        assertEquals(0, result.totalRows);
    }

    @Test
    @Transactional
    void managerConflictInFileIsRejected() throws Exception {
        File file = workbook(Arrays.asList(
                row("u1", "张三", "13800000010", "预检测试公司/技术中心/研发部", "是"),
                row("u2", "李四", "13800000011", "预检测试公司/技术中心/研发部", "是")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "部门负责人".equals(e.column)));
    }


    @Test
    @Transactional
    void existingEmployeeWithSameProfileCanBeLinked() throws Exception {
        EmployeeEntity existing = new EmployeeEntity();
        existing.employeeId = "emp_link_1";
        existing.name = "张三";
        existing.mobile = "13800000020";
        existing.gender = 1;
        existing.createDt = System.currentTimeMillis();
        existing.updateDt = existing.createDt;
        employeeEntityRepository.save(existing);

        File file = workbook(Collections.singletonList(row("", "张三", "13800000020",
                "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "已有人员同资料应允许关联：" + describe(result));
        assertEquals("emp_link_1", result.rows.get(0).existingEmployeeId);
    }

    @Test
    @Transactional
    void levelAndJoinTimeFormatIsReported() throws Exception {
        String[] data = row("u1", "张三", "13800000021", "预检测试公司/技术中心/研发部", "否");
        data[12] = "2022/01/01";
        data[14] = "abc";
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "入职时间".equals(e.column)));
        assertTrue(result.errors.stream().anyMatch(e -> "级别".equals(e.column)));
    }

    @Test
    @Transactional
    void jobNumberConflictInDatabaseIsReported() throws Exception {
        EmployeeEntity existing = new EmployeeEntity();
        existing.employeeId = "emp_job_1";
        existing.name = "已有员工";
        existing.mobile = "13800000022";
        existing.gender = 1;
        existing.createDt = System.currentTimeMillis();
        existing.updateDt = existing.createDt;
        employeeEntityRepository.save(existing);
        EmploymentEntity employment = new EmploymentEntity();
        employment.employeeId = "emp_job_1";
        employment.companyId = company;
        employment.jobNumber = "J-EXIST";
        employment.status = EmploymentEntity.STATUS_ACTIVE;
        employment.createDt = System.currentTimeMillis();
        employment.updateDt = employment.createDt;
        employmentRepository.save(employment);

        String[] data = row("", "新员工", "13800000023", "预检测试公司/技术中心/研发部", "否");
        data[5] = "J-EXIST";
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "工号".equals(e.column)));
    }

    @Test
    @Transactional
    void multiDepartmentWithManagerMappingPasses() throws Exception {
        String[] data = row("u1", "张三", "13800000024",
                "预检测试公司/技术中心/研发部,预检测试公司/市场部", "是,否");
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "多部门应通过：" + describe(result));
        assertEquals(2, result.rows.get(0).leafPaths.size());
        assertTrue(result.managerByPath.containsKey("预检测试公司/技术中心/研发部"));
        assertFalse(result.managerByPath.containsKey("预检测试公司/市场部"));
    }

    @Test
    @Transactional
    void duplicateUserIdInFileIsReported() throws Exception {
        File file = workbook(Arrays.asList(
                row("dup_user", "张三", "13800000025", "预检测试公司/技术中心/研发部", "否"),
                row("dup_user", "李四", "13800000026", "预检测试公司/技术中心/研发部", "否")));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "用户ID".equals(e.column) && e.reason.contains("重复")));
    }

    @Test
    @Transactional
    void emptyDataRowsIsReported() throws Exception {
        File file = workbook(Collections.emptyList());
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.stream().anyMatch(e -> "文件".equals(e.column)));
    }

    @Test
    @Transactional
    void superAdminCanImportAcrossCompanies() throws Exception {
        int companyB = createOrganization("预检第二公司", 0, 0);
        int deptB = createOrganization("B研发部", companyB, 1);
        organizationTreeCache.invalidate();

        String[] data = row("u1", "张三", "13800000027",
                "预检测试公司/技术中心/研发部,预检第二公司/B研发部", "否,否");
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, ScopeContext.platform(false));
        assertTrue(result.errors.isEmpty(), () -> "超管跨公司导入应通过：" + describe(result));
        assertTrue(result.organizations.containsKey("预检第二公司/B研发部"));
        assertEquals(deptB, result.organizations.get("预检第二公司/B研发部").existingId);
    }

    @Test
    @Transactional
    void departmentAdminCannotImportIntoAnotherCompany() throws Exception {
        int companyB = createOrganization("预检第三公司", 0, 0);
        createOrganization("C研发部", companyB, 1);
        organizationTreeCache.invalidate();
        ScopeContext deptScope = departmentAdminScope("dev_admin5", dev);

        String[] data = row("u1", "张三", "13800000028",
                "预检测试公司/技术中心/研发部,预检第三公司/C研发部", "否,否");
        File file = workbook(Collections.singletonList(data));
        PrecheckResult result = importPrecheck.validate(file, deptScope);
        assertFalse(result.errors.isEmpty());
    }

    // ------------------------------------------------------------------ helpers

    private ScopeContext departmentAdminScope(String account, int scopeOrgId) {
        User user = new User();
        user.setAccount(account);
        user.setRole(User.ROLE_ADMIN);
        user.setStatus(0);
        userRepository.save(user);
        AdminScopeEntity scope = new AdminScopeEntity();
        scope.adminAccount = account;
        scope.scopeType = AdminScopeEntity.TYPE_DEPARTMENT;
        scope.organizationId = scopeOrgId;
        scope.includeChildren = true;
        scope.createDt = System.currentTimeMillis();
        adminScopeRepository.save(scope);
        return scopeService.adminScope(user);
    }

    private int createOrganization(String name, int parentId, int depth) {
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = name;
        entity.parentId = parentId;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.orgType = parentId == 0 ? OrganizationEntity.TYPE_COMPANY : OrganizationEntity.TYPE_DEPARTMENT;
        entity.createDt = now;
        entity.updateDt = now;
        entity.companyId = parentId == 0 ? 0 : organizationTreeCache.companyOf(parentId);
        organizationEntityRepository.save(entity);
        if (parentId == 0) {
            entity.companyId = entity.id;
            organizationEntityRepository.save(entity);
        }
        organizationTreeCache.invalidate();
        return entity.id;
    }

    /** 16 列：用户ID、姓名、手机号、邮箱、部门、工号、性别、城市、类型、负责人、工位、分机、入职时间、职务、级别、密码 */
    private String[] row(String userId, String name, String mobile, String department, String manager) {
        return new String[]{userId, name, mobile, "", department, "", "", "",
                "", manager, "", "", "", "", "", ""};
    }

    private File workbook(List<String[]> dataRows) throws Exception {
        return workbookWithHeaders(HEADERS, dataRows);
    }

    private File workbookWithHeaders(String[] headers, List<String[]> dataRows) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("组织架构");
            Row notes = sheet.createRow(0);
            notes.createCell(0).setCellValue("填表说明：请勿修改表结构");
            Row headerRow = sheet.createRow(1);
            for (int i = 0; i < headers.length; i++) {
                headerRow.createCell(i).setCellValue(headers[i]);
            }
            int rowIndex = 2;
            for (String[] data : dataRows) {
                Row row = sheet.createRow(rowIndex++);
                for (int i = 0; i < data.length; i++) {
                    row.createCell(i).setCellValue(data[i]);
                }
            }
            File file = File.createTempFile("import-precheck-", ".xlsx");
            file.deleteOnExit();
            try (FileOutputStream fos = new FileOutputStream(file)) {
                workbook.write(fos);
            }
            return file;
        }
    }

    private String describe(PrecheckResult result) {
        StringBuilder builder = new StringBuilder();
        for (cn.wildfirechat.org.importer.ImportError error : result.errors) {
            builder.append("[").append(error.rowNo).append(":").append(error.column).append("]")
                    .append(error.reason).append("; ");
        }
        return builder.toString();
    }
}
