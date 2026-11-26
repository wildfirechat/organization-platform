package cn.wildfirechat.org;

import cn.wildfirechat.org.exception.IMServerException;
import cn.wildfirechat.org.pojo.*;
import cn.wildfirechat.org.pojo.UpdateEmployeePasswordRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.FileCopyUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RequestMapping(value = "/api/")
@RestController
public class ApiController {
    private static final Logger LOG = LoggerFactory.getLogger(ApiController.class);
    @Autowired
    private Service mService;

    @Autowired
    private cn.wildfirechat.org.config.SystemConfigService systemConfigService;

    @Autowired
    private cn.wildfirechat.org.robot.CompanyRobotService companyRobotService;

    private void recordOpLog(String operation, String value, Object result) {
        recordOpLog(operation, value, result, 0, null, null);
    }

    private void recordOpLog(String operation, String value, Object result,
                             int companyId, String targetType, String targetId) {
        boolean success = false;
        if (result instanceof RestResult) {
            success = ((RestResult) result).getCode() == 0;
        }
        mService.recordOpLog(mService.getUserId(), operation, value, success, companyId, targetType, targetId);
    }

    @ResponseBody
    @ExceptionHandler(cn.wildfirechat.org.exception.ScopeDeniedException.class)
    public Object handleScopeDenied(cn.wildfirechat.org.exception.ScopeDeniedException e) {
        LOG.warn("Request denied by scope: {}", e.getMessage());
        return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
    }

    @ResponseBody
    @ExceptionHandler(Exception.class)
    public Object handleException(Exception e) {
        LOG.error("handleException: {}", e.getLocalizedMessage(), e);
        if(e instanceof IMServerException) {
            return RestResult.error(RestResult.RestCode.ERROR_IM_SERVER_ERROR);
        } else {
            return RestResult.error(RestResult.RestCode.ERROR_SERVER_ERROR);
        }
    }

    /*
    管理后台登陆
     */
    @PostMapping(value = "login", produces = "application/json;charset=UTF-8")
    public Object login(@RequestBody LoginRequest request, HttpServletResponse response) {
        LOG.info("Request: login, account: {}", request.getAccount());
        return mService.login(response, request.getAccount(), request.getPassword());
    }

    /*
    客户端登陆
    */
    @PostMapping(value = "user_login", produces = "application/json;charset=UTF-8")
    public Object userLogin(@RequestBody ClientLoginRequest request, HttpServletResponse response) {
        LOG.info("Request: user_login");
        return mService.clientLogin(response, request.authCode);
    }

    /*
    管理后台修改密码
     */
    @PostMapping(value = "update_pwd", produces = "application/json;charset=UTF-8")
    public Object updatePwd(@RequestBody UpdatePasswordRequest request) {
        LOG.info("Request: update_pwd");
        Object result = mService.updatePassword(request.oldPassword, request.newPassword);
        recordOpLog("修改管理员密码", "", result);
        return result;
    }

    /*
    获取当前用户ID，管理后台和客户端都可以使用
     */
    /** 客户端获取某公司的机器人列表（按 sort 升序） */
    @PostMapping(value = "company/robots", produces = "application/json;charset=UTF-8")
    public Object companyRobots(@RequestBody CompanyRobotRequest request) {
        LOG.info("Request: company robots, companyId: {}", request == null ? 0 : request.companyId);
        return companyRobotService.listForClient(request);
    }

    @GetMapping(value = "account", produces = "application/json;charset=UTF-8")
    public Object getAccount() {
        LOG.info("Request: getAccount");
        return mService.getAccount();
    }

    /*
    管理后台上传图片
     */
    @PostMapping(value = "media/upload")
    public Object uploadMedia(@RequestParam("file") MultipartFile file) throws Exception {
        LOG.info("Request: uploadMedia, fileName: {}, size: {}", file.getOriginalFilename(), file.getSize());
        return mService.uploadMedia(file);
    }

    /**
     * 创建组织
     *
     * @param organizationPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/create", produces = "application/json;charset=UTF-8")
    public Object createOrganization(@RequestBody OrganizationPojo organizationPojo) throws Exception {
        LOG.info("Request: createOrganization, name: {}, parentId: {}", organizationPojo.name, organizationPojo.parentId);
        Object result = mService.createOrganization(organizationPojo);
        recordOpLog("创建部门", "部门ID：" + organizationPojo.id + "，名称：" + organizationPojo.name, result,
                organizationPojo.parentId > 0 ? mService.companyIdOf(organizationPojo.parentId) : 0,
                "organization", String.valueOf(organizationPojo.id));
        return result;
    }

    /**
     * 更新组织
     *
     * @param organizationPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/update", produces = "application/json;charset=UTF-8")
    public Object updateOrganization(@RequestBody OrganizationPojo organizationPojo) throws Exception {
        LOG.info("Request: updateOrganization, id: {}, name: {}", organizationPojo.id, organizationPojo.name);
        Object result = mService.updateOrganization(organizationPojo);
        recordOpLog("更新部门", "部门ID：" + organizationPojo.id + "，名称：" + organizationPojo.name, result,
                mService.companyIdOf(organizationPojo.id), "organization", String.valueOf(organizationPojo.id));
        return result;
    }

    @Transactional
    @PostMapping(value = "organization/set_manager", produces = "application/json;charset=UTF-8")
    public Object setOrganizationManager(@RequestBody SetOrganizationManagerPojo pojo) throws Exception {
        LOG.info("Request: setOrganizationManager, id: {}, managerId: {}", pojo.id, pojo.managerId);
        Object result = mService.setOrganizationManager(pojo.id, pojo.managerId);
        recordOpLog("设置部门管理员", "部门ID：" + pojo.id + "，管理员ID：" + pojo.managerId, result,
                mService.companyIdOf(pojo.id), "organization", String.valueOf(pojo.id));
        return result;
    }

    /**
     * 移动组织
     *
     * @param moveOrganizationPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/move", produces = "application/json;charset=UTF-8")
    public Object moveOrganization(@RequestBody MoveOrganizationPojo moveOrganizationPojo) throws Exception {
        LOG.info("Request: moveOrganization, organizationId: {}, newParentId: {}", moveOrganizationPojo.organizationId, moveOrganizationPojo.newParentId);
        Object result = mService.moveOrganization(moveOrganizationPojo.organizationId, moveOrganizationPojo.newParentId);
        recordOpLog("移动部门", "部门ID：" + moveOrganizationPojo.organizationId + "，新父部门ID：" + moveOrganizationPojo.newParentId, result,
                mService.companyIdOf(moveOrganizationPojo.organizationId), "organization", String.valueOf(moveOrganizationPojo.organizationId));
        return result;
    }

    /**
     * 查询组织
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/query", produces = "application/json;charset=UTF-8")
    public Object queryOrganization(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: queryOrganization, id: {}", idPojo.id);
        return mService.queryOrganization(idPojo.id);
    }

    /**
     * 查询组织，返回被查询组织及其子组织
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/query_ex", produces = "application/json;charset=UTF-8")
    public Object queryOrganizationEx(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: queryOrganizationEx, id: {}", idPojo.id);
        return mService.queryOrganizationEx(idPojo.id);
    }

    /**
     * 批量查询组织
     *
     * @param listPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/query_list", produces = "application/json;charset=UTF-8")
    public Object queryBatchOrganization(@RequestBody OrganizationIdListPojo listPojo) throws Exception {
        LOG.info("Request: queryBatchOrganization, ids: {}", listPojo.ids);
        return mService.queryListOrganization(listPojo.ids);
    }

    /**
     * 查找根组织
     *
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/root", produces = "application/json;charset=UTF-8")
    public Object queryRootOrganization() throws Exception {
        LOG.info("Request: queryRootOrganization");
        return mService.queryRootOrganization();
    }

    /**
     * 搜索组织
     *
     * @param searchPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/search", produces = "application/json;charset=UTF-8")
    public Object searchOrganization(@RequestBody SearchOrganizationPojo searchPojo) throws Exception {
        LOG.info("Request: searchOrganization, keyword: {}, page: {}, count: {}", searchPojo.keyword, searchPojo.page, searchPojo.count);
        return mService.searchOrganization(searchPojo.keyword, searchPojo.page, searchPojo.count);
    }

    /**
     * 删除组织前检查：子部门数、直属员工数、是否允许删除、员工去向。
     * 前端据此展示确认文案，服务端删除时仍会再次校验。
     */
    @PostMapping(value = "organization/delete_info", produces = "application/json;charset=UTF-8")
    public Object queryOrganizationDeleteInfo(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: queryOrganizationDeleteInfo, id: {}", idPojo.id);
        return mService.queryOrganizationDeleteInfo(idPojo.id);
    }

    /**
     * 删除组织
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/delete", produces = "application/json;charset=UTF-8")
    public Object deleteOrganization(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: deleteOrganization, id: {}", idPojo.id);
        Object result = mService.deleteOrganization(idPojo.id);
        recordOpLog("删除部门", "部门ID：" + idPojo.id, result,
                mService.companyIdOf(idPojo.id), "organization", String.valueOf(idPojo.id));
        return result;
    }

    /**
     * 获取组织下的成员ID列表
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/employees", produces = "application/json;charset=UTF-8")
    public Object organizationEmployees(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: organizationEmployees, id: {}", idPojo.id);
        return mService.organizationEmployees(idPojo.id);
    }

    /**
     * 获取多个组织下的成员ID列表
     *
     * @param idsPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "organization/batch_employees", produces = "application/json;charset=UTF-8")
    public Object organizationsEmployees(@RequestBody OrganizationIdListPojo idsPojo) throws Exception {
        LOG.info("Request: organizationsEmployees, ids: {}", idsPojo.ids);
        return mService.organizationBatchEmployees(idsPojo.ids);
    }

    /**
     * 今日使用情况：该部门及其所有子部门中，今天登录过 IM 且会话仍然有效的用户，
     * 按最后一次活跃时间倒序。数据取自野火 IM 库的 t_user_session。
     *
     * @param request organizationId / page / count
     * @return 分页后的用户列表
     */
    @PostMapping(value = "usage/today", produces = "application/json;charset=UTF-8")
    public Object getTodayUsage(@RequestBody UsageTodayRequest request) throws Exception {
        LOG.info("Request: getTodayUsage, organizationId: {}, page: {}, count: {}",
                request.organizationId, request.page, request.count);
        return mService.getTodayUsage(request.organizationId, request.page, request.count);
    }

    /**
     * 导出「今日使用情况」CSV：在线用户在前、未登录用户在后，覆盖该部门（含所有子部门）全部成员。
     * 返回 CSV 文本（带 UTF-8 BOM），由前端落成 .csv 文件下载。
     *
     * @param request organizationId
     */
    @PostMapping(value = "usage/today/export", produces = "application/json;charset=UTF-8")
    public Object exportTodayUsage(@RequestBody UsageTodayRequest request) throws Exception {
        LOG.info("Request: exportTodayUsage, organizationId: {}", request.organizationId);
        return mService.exportTodayUsage(request.organizationId);
    }

    /**
     * 创建工作群
     *
     * @param groupPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/create_group", produces = "application/json;charset=UTF-8")
    public Object createOrganizationGroup(@RequestBody OrganizationGroupPojo groupPojo) throws Exception {
        LOG.info("Request: createOrganizationGroup, id: {}, groupId: {}", groupPojo.id, groupPojo.groupId);
        Object result = mService.createOrganizationGroup(groupPojo.id, groupPojo.groupId);
        recordOpLog("创建工作群", "部门ID：" + groupPojo.id + "，群ID：" + groupPojo.groupId, result,
                mService.companyIdOf(groupPojo.id), "organization", String.valueOf(groupPojo.id));
        return result;
    }

    /**
     * 解散工作群
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/dismiss_group", produces = "application/json;charset=UTF-8")
    public Object dismissOrganizationGroup(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: dismissOrganizationGroup, id: {}", idPojo.id);
        Object result = mService.dismissOrganizationGroup(idPojo.id);
        recordOpLog("解散工作群", "部门ID：" + idPojo.id, result,
                mService.companyIdOf(idPojo.id), "organization", String.valueOf(idPojo.id));
        return result;
    }

    /**
     * 修复工作群
     *
     * @param idPojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "organization/repair_group", produces = "application/json;charset=UTF-8")
    public Object repairOrganizationGroup(@RequestBody OrganizationIdPojo idPojo) throws Exception {
        LOG.info("Request: repairOrganizationGroup, id: {}", idPojo.id);
        Object result = mService.repairOrganizationGroup(idPojo.id);
        recordOpLog("修复工作群", "部门ID：" + idPojo.id, result,
                mService.companyIdOf(idPojo.id), "organization", String.valueOf(idPojo.id));
        return result;
    }

    /**
     * 创建员工
     *
     * @param employeePojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "employee/create", produces = "application/json;charset=UTF-8")
    public Object createEmployee(@RequestBody EmployeePojo employeePojo) throws Exception {
        LOG.info("Request: createEmployee, employeeId: {}, name: {}, organizationId: {}", employeePojo.employeeId, employeePojo.name, employeePojo.organizationId);
        Object result = mService.createEmployee(employeePojo);
        recordOpLog("添加新员工", "姓名：" + employeePojo.name + "，手机号：" + employeePojo.mobile + "，用户ID：" + employeePojo.employeeId, result,
                mService.companyIdOf(employeePojo.organizationId), "employee", employeePojo.employeeId);
        return result;
    }

    /**
     * 更新员工信息
     *
     * @param employeePojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "employee/update", produces = "application/json;charset=UTF-8")
    public Object updateEmployee(@RequestBody EmployeePojo employeePojo) throws Exception {
        LOG.info("Request: updateEmployee, employeeId: {}, name: {}", employeePojo.employeeId, employeePojo.name);
        Object result = mService.updateEmployee(employeePojo);
        recordOpLog("更新员工信息", "姓名：" + employeePojo.name + "，用户ID：" + employeePojo.employeeId, result,
                employeePojo.organizationId > 0 ? mService.companyIdOf(employeePojo.organizationId) : 0,
                "employee", employeePojo.employeeId);
        return result;
    }

    /**
     * 员工转移部门
     *
     * @param moveEmployeePojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "employee/move", produces = "application/json;charset=UTF-8")
    public Object moveEmployee(@RequestBody MoveEmployeePojo moveEmployeePojo) throws Exception {
        LOG.info("Request: moveEmployee, employeeId: {}, organizations: {}", moveEmployeePojo.employeeId, moveEmployeePojo.organizations);
        Object result = mService.moveEmployee(moveEmployeePojo.employeeId, moveEmployeePojo.organizations);
        recordOpLog("员工转移部门", "用户ID：" + moveEmployeePojo.employeeId + "，目标部门：" + moveEmployeePojo.organizations, result,
                moveEmployeePojo.organizations == null || moveEmployeePojo.organizations.isEmpty() ? 0
                        : mService.companyIdOf(moveEmployeePojo.organizations.get(0)),
                "employee", moveEmployeePojo.employeeId);
        return result;
    }

    /**
     * 获取员工信息
     *
     * @param employeeId
     * @return
     * @throws Exception
     */
    @PostMapping(value = "employee/query", produces = "application/json;charset=UTF-8")
    public Object queryEmployee(@RequestBody EmployeeId employeeId) throws Exception {
        LOG.info("Request: queryEmployee, employeeId: {}", employeeId.employeeId);
        return mService.queryEmployee(employeeId.employeeId);
    }

    /**
     * 获取员工信息，返回额外的员工关系信息
     *
     * @param employeeId
     * @return
     * @throws Exception
     */
    @PostMapping(value = "employee/query_ex", produces = "application/json;charset=UTF-8")
    public Object queryEmployeeEx(@RequestBody EmployeeId employeeId) throws Exception {
        LOG.info("Request: queryEmployeeEx, employeeId: {}", employeeId.employeeId);
        return mService.queryEmployeeEx(employeeId.employeeId);
    }

    /**
     * 批量获取员工信息
     *
     * @param idList
     * @return
     * @throws Exception
     */
    @PostMapping(value = "employee/query_list", produces = "application/json;charset=UTF-8")
    public Object queryListEmployee(@RequestBody EmployeeIdList idList) throws Exception {
        LOG.info("Request: queryListEmployee, employeeIds: {}", idList.employeeIds);
        return mService.queryListEmployee(idList.employeeIds);
    }

    /**
     * 删除员工
     *
     * @param pojo
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "employee/delete", produces = "application/json;charset=UTF-8")
    public Object deleteEmployee(@RequestBody DeleteEmployeePojo pojo) throws Exception {
        LOG.info("Request: deleteEmployee, employeeId: {}, destroyIMUser: {}", pojo.employeeId, pojo.destroyIMUser);
        Object result = mService.deleteEmployee(pojo.employeeId, pojo.destroyIMUser);
        recordOpLog("删除员工", "用户ID：" + pojo.employeeId + "，是否删除IM用户：" + pojo.destroyIMUser, result);
        return result;
    }

    /**
     * 修改员工密码
     *
     * @param request
     * @return
     * @throws Exception
     */
    @Transactional
    @PostMapping(value = "employee/update_password", produces = "application/json;charset=UTF-8")
    public Object updateEmployeePassword(@RequestBody UpdateEmployeePasswordRequest request) throws Exception {
        LOG.info("Request: updateEmployeePassword, employeeId: {}", request.getEmployeeId());
        Object result = mService.updateEmployeePassword(request.getEmployeeId(), request.getPassword());
        recordOpLog("修改员工密码", "用户ID：" + request.getEmployeeId(), result, 0, "employee", request.getEmployeeId());
        return result;
    }

    /*
    高管名单：列表（连员工表）、批量添加、移除
     */
    @PostMapping(value = "executive/list", produces = "application/json;charset=UTF-8")
    public Object listExecutives(@RequestBody(required = false) ExecutiveRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        LOG.info("Request: listExecutives, companyId: {}", companyId);
        return mService.listExecutives(companyId);
    }

    @Transactional
    @PostMapping(value = "executive/add", produces = "application/json;charset=UTF-8")
    public Object addExecutives(@RequestBody ExecutiveRequest request) {
        List<String> ids = request.employeeIds;
        if ((ids == null || ids.isEmpty()) && request.employeeId != null && !request.employeeId.isEmpty()) {
            ids = Collections.singletonList(request.employeeId);
        }
        LOG.info("Request: addExecutives, companyId: {}, employeeIds: {}", request.companyId, ids);
        Object result = mService.addExecutives(request.companyId, ids);
        recordOpLog("添加高管", "公司ID：" + request.companyId + "，用户ID：" + ids, result,
                request.companyId, "executive", ids == null ? null : ids.toString());
        return result;
    }

    @PostMapping(value = "executive/delete", produces = "application/json;charset=UTF-8")
    public Object deleteExecutive(@RequestBody ExecutiveRequest request) {
        LOG.info("Request: deleteExecutive, companyId: {}, employeeId: {}",
                request.companyId, request.employeeId);
        Object result = mService.deleteExecutive(request.companyId, request.employeeId);
        recordOpLog("移除高管", "公司ID：" + request.companyId + "，用户ID：" + request.employeeId, result,
                request.companyId, "executive", request.employeeId);
        return result;
    }

    /**
     * 未分配员工：没有任何有效组织关系（通常是历史删除组织遗留），管理后台用虚拟节点展示并处理
     */
    @PostMapping(value = "employee/unassigned", produces = "application/json;charset=UTF-8")
    public Object queryUnassignedEmployees(@RequestBody PageRequestPojo request) throws Exception {
        LOG.info("Request: queryUnassignedEmployees, page: {}, count: {}", request.page, request.count);
        return mService.queryUnassignedEmployees(request.page, request.count);
    }

    /**
     * 搜索员工
     *
     * @param searchPojo
     * @return
     * @throws Exception
     */
    @PostMapping(value = "employee/search", produces = "application/json;charset=UTF-8")
    public Object searchEmployeeByName(@RequestBody SearchEmployeePojo searchPojo) throws Exception {
        LOG.info("Request: searchEmployeeByName, keyword: {}, organizationId: {}, page: {}, count: {}", searchPojo.keyword, searchPojo.organizationId, searchPojo.page, searchPojo.count);
        return mService.searchEmployee(searchPojo.keyword, searchPojo.organizationId, searchPojo.root, searchPojo.page, searchPojo.count);
    }

    /**
     * 获取员工关系
     *
     * @param employeeId
     * @return
     * @throws Exception
     */
    @PostMapping(value = "relationship/employee", produces = "application/json;charset=UTF-8")
    public Object queryEmployeeRelationship(@RequestBody EmployeeId employeeId) throws Exception {
        LOG.info("Request: queryEmployeeRelationship, employeeId: {}", employeeId.employeeId);
        return mService.queryEmployeeRelationship(employeeId.employeeId);
    }

    @ResponseBody
    @RequestMapping(value = "template", method = RequestMethod.GET)
    public String fileDownload(HttpServletResponse response)throws Exception{
        String fileName = "Import_template.xlsx";
        ResourceLoader resourceLoader = new DefaultResourceLoader();
        Resource resource = resourceLoader.getResource("classpath:" + fileName);

        if(!resource.exists()){
            System.out.println("模版文件不存在："+fileName);
            return "模版不存在，下载失败!";
        }else {
            //第一步：设置响应类型
            response.setContentType("application/force-download");//应用程序强制下载
            //第二读取文件
            InputStream inputStream = resource.getInputStream();
            //设置响应头，对文件进行url编码
            fileName = URLEncoder.encode(fileName, "UTF-8");
            response.setHeader("Content-Disposition", "attachment;filename="+fileName);
            response.setContentLength((int) resource.contentLength());

            //第三步：读文件写入http响应
            FileCopyUtils.copy(inputStream, response.getOutputStream());
            inputStream.close();
            return "下载成功!";
        }
    }

    /**
     * 客户端通讯录版本号：组织/人员/可见性变更后自增，客户端据此判断是否需要刷新缓存
     */
    @GetMapping(value = "org_version", produces = "application/json;charset=UTF-8")
    public Object getOrgVersion() {
        return RestResult.ok(systemConfigService.getOrgVersion());
    }

    /**
     * 移出部门：只处理该部门任职，需要该部门的管理权限
     */
    @Transactional
    @PostMapping(value = "employee/remove_department", produces = "application/json;charset=UTF-8")
    public Object removeEmployeeFromDepartment(@RequestBody EmployeeCompanyOperationPojo pojo) throws Exception {
        LOG.info("Request: removeEmployeeFromDepartment, employeeId: {}, departmentId: {}", pojo.employeeId, pojo.departmentId);
        Object result = mService.removeFromDepartment(pojo.employeeId, pojo.departmentId);
        recordOpLog("移出部门", "用户ID：" + pojo.employeeId + "，部门ID：" + pojo.departmentId, result,
                mService.companyIdOf(pojo.departmentId), "employee", pojo.employeeId);
        return result;
    }

    /**
     * 从本公司离职：只处理本公司任职；无任何有效任职时系统自动删除 IM 用户
     */
    @Transactional
    @PostMapping(value = "employee/leave_company", produces = "application/json;charset=UTF-8")
    public Object leaveCompany(@RequestBody EmployeeCompanyOperationPojo pojo) throws Exception {
        LOG.info("Request: leaveCompany, employeeId: {}, companyId: {}", pojo.employeeId, pojo.companyId);
        Object result = mService.leaveCompany(pojo.employeeId, pojo.companyId);
        recordOpLog("本公司离职", "用户ID：" + pojo.employeeId + "，公司ID：" + pojo.companyId, result,
                pojo.companyId, "employee", pojo.employeeId);
        return result;
    }

    /**
     * 跨公司调动（仅超级管理员）
     */
    @Transactional
    @PostMapping(value = "employee/transfer_company", produces = "application/json;charset=UTF-8")
    public Object transferCompany(@RequestBody EmployeeCompanyOperationPojo pojo) throws Exception {
        LOG.info("Request: transferCompany, employeeId: {}, {} -> {}", pojo.employeeId, pojo.fromCompanyId, pojo.toCompanyId);
        Object result = mService.transferCompany(pojo.employeeId, pojo.fromCompanyId, pojo.toCompanyId,
                pojo.toDepartmentId, pojo.employment);
        recordOpLog("跨公司调动", "用户ID：" + pojo.employeeId + "，从公司：" + pojo.fromCompanyId + "，到公司：" + pojo.toCompanyId, result,
                pojo.toCompanyId, "employee", pojo.employeeId);
        return result;
    }

    @ResponseBody
    @PostMapping(value = "/import")
    public Object uploadFiles(@RequestParam("file") MultipartFile file) throws IOException {
        LOG.info("Request: importOrganization, fileName: {}, size: {}", file.getOriginalFilename(), file.getSize());
        Object result = mService.importOrganization(file);
        recordOpLog("提交批量导入", "文件名：" + file.getOriginalFilename() + "，大小：" + file.getSize() + " 字节", result);
        return result;
    }

    @ResponseBody
    @GetMapping(value = "/import/{jobId}", produces = "application/json;charset=UTF-8")
    public Object queryImportJob(@PathVariable("jobId") String jobId) {
        LOG.info("Request: queryImportJob, jobId: {}", jobId);
        return mService.queryImportJob(jobId);
    }

    /**
     * 导入预检错误明细：整文件预检会汇总全部错误，前端按行号定位
     */
    @ResponseBody
    @GetMapping(value = "/import/{jobId}/errors", produces = "application/json;charset=UTF-8")
    public Object queryImportJobErrors(@PathVariable("jobId") String jobId,
                                       @RequestParam(name = "page", defaultValue = "0") int page,
                                       @RequestParam(name = "count", defaultValue = "100") int count) {
        LOG.info("Request: queryImportJobErrors, jobId: {}, page: {}, count: {}", jobId, page, count);
        return mService.queryImportJobErrors(jobId, page, count);
    }

    @ResponseBody
    @Transactional
    @PostMapping(value = "/reset_all")
    public Object resetAll() throws IOException {
        LOG.info("Request: resetAll");
        Object result = mService.resetAll();
        recordOpLog("清除所有数据", "", result);
        return result;
    }

    @ResponseBody
    @PostMapping(value = "/logs")
    public Object getLogs(@RequestParam(name = "page", defaultValue = "0")int page, @RequestParam(name = "count", defaultValue = "20")int count) throws IOException {
        LOG.info("Request: getLogs, page: {}, count: {}", page, count);
        return mService.getLogs(page, count);
    }

    @ResponseBody
    @PostMapping(value = "/logs/clear")
    public Object clearLogs() {
        LOG.info("Request: clearLogs");
        return mService.clearOperationLogs();
    }
}
