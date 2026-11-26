package cn.wildfirechat.org;


import cn.wildfirechat.org.exception.IMServerException;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.pojo.OrganizationPojo;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletResponse;
import java.util.List;

public interface Service {
    RestResult login(HttpServletResponse response, String account, String password);
    RestResult clientLogin(HttpServletResponse response, String authcode);
    RestResult updatePassword(String oldPassword, String newPassword);
    RestResult getAccount();
    RestResult uploadMedia(MultipartFile file) throws Exception;
    RestResult createOrganization(OrganizationPojo organizationPojo) throws Exception;
    RestResult updateOrganization(OrganizationPojo organizationPojo) throws Exception;
    RestResult setOrganizationManager(int id, String managerId) throws Exception;
    RestResult moveOrganization(int id, int newParentId) throws Exception;
    RestResult queryOrganization(int id);
    RestResult queryOrganizationEx(int id);
    RestResult queryListOrganization(List<Integer> ids);
    RestResult queryRootOrganization();
    RestResult searchOrganization(String keyword, int page, int count);
    RestResult organizationEmployees(int id);
    RestResult organizationBatchEmployees(List<Integer> ids);
    RestResult getTodayUsage(int organizationId, int page, int count);
    RestResult exportTodayUsage(int organizationId);
    RestResult deleteOrganization(int id) throws IMServerException, Exception;
    RestResult createOrganizationGroup(int id, String groupId) throws IMServerException;
    RestResult dismissOrganizationGroup(int id) throws IMServerException;
    RestResult repairOrganizationGroup(int id) throws IMServerException;

    RestResult createEmployee(EmployeePojo employeePojo) throws Exception;
    RestResult updateEmployee(EmployeePojo employeePojo) throws Exception;
    RestResult moveEmployee(String employeeId, List<Integer> organizations) throws Exception;
    RestResult queryEmployee(String employeeId);
    RestResult queryEmployeeEx(String employeeId);
    RestResult queryListEmployee(List<String> employeeIds);
    RestResult deleteEmployee(String employeeId, boolean destroyIMUser) throws Exception;
    /** 移出部门：只处理该部门任职 */
    RestResult removeFromDepartment(String employeeId, int departmentId);
    /** 从本公司离职：只处理本公司任职，无有效任职时自动删除 IM 用户 */
    RestResult leaveCompany(String employeeId, int companyId) throws Exception;
    /** 跨公司调动（仅超级管理员） */
    RestResult transferCompany(String employeeId, int fromCompanyId, int toCompanyId, int toDepartmentId, EmployeePojo employeeInfo) throws Exception;
    RestResult searchEmployee(String keyword, int organizationId, boolean root, int page, int count);
    RestResult updateEmployeePassword(String employeeId, String password) throws Exception;

    RestResult queryEmployeeRelationship(String employeeId);

    /** 删除组织前检查：子部门数、直属员工数、是否允许删除、删除后员工去向 */
    RestResult queryOrganizationDeleteInfo(int id);

    /** 未分配员工（没有任何有效组织关系，通常是历史删除组织遗留） */
    RestResult queryUnassignedEmployees(int page, int count);
    RestResult importOrganization(MultipartFile file);
    RestResult queryImportJob(String jobId);
    /** 导入预检错误明细（普通管理员只能查自己的任务） */
    RestResult queryImportJobErrors(String jobId, int page, int count);
    RestResult resetAll();

    /** 高管名单：与员工表 join，按加入时间倒序 */
    RestResult listExecutives(int companyId);
    /** 批量加入高管名单（已存在的忽略）；返回实际新增数量 */
    RestResult addExecutives(int companyId, List<String> employeeIds);
    /** 移出高管名单 */
    RestResult deleteExecutive(int companyId, String employeeId);

    /** 当前登录主体 ID（管理员账号或客户端员工 ID），无登录态时返回 null */
    String getUserId();

    /** 组织所属公司，用于操作日志归属与前端展示 */
    int companyIdOf(int organizationId);

    void recordOpLog(String operation, String value, boolean success);
    void recordOpLog(String userId, String operation, String value, boolean success);
    void recordOpLog(String userId, String operation, String value, boolean success,
                     int companyId, String targetType, String targetId);
    RestResult getLogs(int page, int count);
    RestResult clearOperationLogs();
}
