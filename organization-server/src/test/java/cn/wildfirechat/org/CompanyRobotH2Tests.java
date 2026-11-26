package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.CompanyRobotEntity;
import cn.wildfirechat.org.jpa.CompanyRobotRepository;
import cn.wildfirechat.org.jpa.OrganizationEntity;
import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.pojo.CompanyRobotPojo;
import cn.wildfirechat.org.pojo.CompanyRobotRequest;
import cn.wildfirechat.org.pojo.PageResponse;
import cn.wildfirechat.org.robot.CompanyRobotService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 公司机器人列表：公司维度、排序、删除、客户端接口。 */
@Transactional
class CompanyRobotH2Tests extends H2IntegrationTestSupport {

    @Autowired
    private CompanyRobotService companyRobotService;
    @Autowired
    private CompanyRobotRepository companyRobotRepository;

    private void loginSuper(String account) {
        createAdminUser(account, User.ROLE_SUPER_ADMIN, 0);
        bindAdmin(account, true);
    }

    private void saveRobot(int companyId, String robotId, int sort) {
        CompanyRobotEntity entity = new CompanyRobotEntity();
        entity.companyId = companyId;
        entity.robotId = robotId;
        entity.robotName = "机器人-" + robotId;
        entity.portraitUrl = "http://example.com/" + robotId + ".png";
        entity.sort = sort;
        entity.createdAt = System.currentTimeMillis();
        companyRobotRepository.save(entity);
    }

    private CompanyRobotRequest request(int companyId, String... robotIds) {
        CompanyRobotRequest request = new CompanyRobotRequest();
        request.companyId = companyId;
        if (robotIds.length == 1) {
            request.robotId = robotIds[0];
        }
        request.robotIds = Arrays.asList(robotIds);
        return request;
    }

    @Test
    void adminListIsOrderedAndCompanyScoped() throws Exception {
        OrganizationEntity companyA = createCompany("机器人A公司");
        OrganizationEntity companyB = createCompany("机器人B公司");
        saveRobot(companyA.id, "robot_b", 2);
        saveRobot(companyA.id, "robot_a", 1);
        saveRobot(companyB.id, "robot_other", 1);

        createAdminUser("robot_company_admin", User.ROLE_ADMIN, 0);
        grantScope("robot_company_admin", companyA.id);
        bindAdmin("robot_company_admin", true);

        @SuppressWarnings("unchecked")
        PageResponse<CompanyRobotPojo> page = (PageResponse<CompanyRobotPojo>)
                companyRobotService.listForAdmin(request(companyA.id)).getResult();
        assertEquals(2, page.contents.size());
        assertEquals("robot_a", page.contents.get(0).robotId);
        assertEquals("robot_b", page.contents.get(1).robotId);
        assertEquals("机器人-robot_a", page.contents.get(0).robotName);

        // 不能查看其它公司的机器人
        assertEquals(RestResult.RestCode.ERROR_NO_RIGHT.code,
                companyRobotService.listForAdmin(request(companyB.id)).getCode());
    }

    @Test
    void adminListSupportsPaginationAndFullIdOrder() {
        OrganizationEntity company = createCompany("分页机器人公司");
        for (int i = 1; i <= 5; i++) {
            saveRobot(company.id, "robot_" + i, i);
        }
        loginSuper("robot_page_super");

        CompanyRobotRequest page0 = new CompanyRobotRequest();
        page0.companyId = company.id;
        page0.page = 0;
        page0.count = 2;
        @SuppressWarnings("unchecked")
        PageResponse<CompanyRobotPojo> first = (PageResponse<CompanyRobotPojo>)
                companyRobotService.listForAdmin(page0).getResult();
        assertEquals(5, first.totalCount);
        assertEquals(3, first.totalPages);
        assertEquals(0, first.currentPage);
        assertEquals(Arrays.asList("robot_1", "robot_2"),
                Arrays.asList(first.contents.get(0).robotId, first.contents.get(1).robotId));

        CompanyRobotRequest page2 = new CompanyRobotRequest();
        page2.companyId = company.id;
        page2.page = 2;
        page2.count = 2;
        @SuppressWarnings("unchecked")
        PageResponse<CompanyRobotPojo> last = (PageResponse<CompanyRobotPojo>)
                companyRobotService.listForAdmin(page2).getResult();
        assertEquals(1, last.contents.size());
        assertEquals("robot_5", last.contents.get(0).robotId);

        CompanyRobotRequest idsRequest = new CompanyRobotRequest();
        idsRequest.companyId = company.id;
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) companyRobotService.listIds(idsRequest).getResult();
        assertEquals(Arrays.asList("robot_1", "robot_2", "robot_3", "robot_4", "robot_5"), ids);
    }

    @Test
    void sortAndDeleteUpdateOrder() throws Exception {
        OrganizationEntity company = createCompany("排序公司");
        saveRobot(company.id, "r1", 1);
        saveRobot(company.id, "r2", 2);
        saveRobot(company.id, "r3", 3);
        loginSuper("robot_super");

        CompanyRobotRequest sortRequest = new CompanyRobotRequest();
        sortRequest.companyId = company.id;
        sortRequest.robotIds = Arrays.asList("r3", "r1", "r2");
        assertEquals(0, companyRobotService.sort(sortRequest).getCode());
        List<CompanyRobotEntity> sorted = companyRobotRepository.findByCompanyIdOrderBySortAsc(company.id);
        assertEquals(Arrays.asList("r3", "r1", "r2"),
                Arrays.asList(sorted.get(0).robotId, sorted.get(1).robotId, sorted.get(2).robotId));

        CompanyRobotRequest deleteRequest = new CompanyRobotRequest();
        deleteRequest.companyId = company.id;
        deleteRequest.robotId = "r1";
        assertEquals(0, companyRobotService.delete(deleteRequest).getCode());
        List<CompanyRobotEntity> after = companyRobotRepository.findByCompanyIdOrderBySortAsc(company.id);
        assertEquals(2, after.size());
        assertEquals(1, after.get(0).sort);
        assertEquals(2, after.get(1).sort);
        // 删除后顺序压缩：r3 在前，r2 在后
        assertEquals("r3", after.get(0).robotId);
        assertEquals("r2", after.get(1).robotId);
    }

    @Test
    void clientCanGetOrderedRobotList() {
        OrganizationEntity company = createCompany("客户端机器人公司");
        OrganizationEntity dept = createDepartment("客户端部门", company.id);
        createEmployee("client_emp", "客户端员工", "13900005001", dept.id);
        seedEmployment("client_emp", company.id, dept.id, true, 0, "员工", "C001");
        seedRelationships("client_emp", dept.id);
        saveRobot(company.id, "robot_x", 2);
        saveRobot(company.id, "robot_y", 1);

        bindClient("client_emp");
        @SuppressWarnings("unchecked")
        List<CompanyRobotPojo> list = (List<CompanyRobotPojo>)
                companyRobotService.listForClient(request(company.id)).getResult();
        assertEquals(2, list.size());
        assertEquals("robot_y", list.get(0).robotId);
        assertEquals("robot_x", list.get(1).robotId);
    }

    @Test
    void addRejectsDuplicateWithoutCallingIm() {
        OrganizationEntity company = createCompany("添加公司");
        saveRobot(company.id, "robot_dup", 1);
        loginSuper("robot_super_add");

        CompanyRobotRequest duplicate = new CompanyRobotRequest();
        duplicate.companyId = company.id;
        duplicate.robotId = "robot_dup";
        assertEquals(RestResult.RestCode.ERROR_ALREADY_EXIST.code,
                companyRobotService.add(duplicate).getCode());

        CompanyRobotRequest empty = new CompanyRobotRequest();
        empty.companyId = company.id;
        empty.robotId = "  ";
        assertEquals(RestResult.RestCode.ERROR_INVALID_PARAMETER.code,
                companyRobotService.add(empty).getCode());
    }

    @Test
    void companyAdminCannotManageOtherCompanyRobots() {
        OrganizationEntity companyA = createCompany("管理A公司");
        OrganizationEntity companyB = createCompany("管理B公司");
        saveRobot(companyB.id, "robot_b", 1);

        createAdminUser("robot_admin_scope", User.ROLE_ADMIN, 0);
        grantScope("robot_admin_scope", companyA.id);
        bindAdmin("robot_admin_scope", true);

        CompanyRobotRequest sortRequest = new CompanyRobotRequest();
        sortRequest.companyId = companyB.id;
        sortRequest.robotIds = Arrays.asList("robot_b");
        assertThrows(cn.wildfirechat.org.exception.ScopeDeniedException.class,
                () -> companyRobotService.sort(sortRequest));
    }
}
