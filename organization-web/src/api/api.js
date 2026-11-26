import axios from './axios.config'
import instance from "./axios.config";

export default {
    async login(params) {
        return axios.post('/login', params)
    },
    async getAccount() {
        return axios.get('/account')
    },
    async getRootOrganization() {
        return axios.post('/organization/root')
    },
    async queryOrganizationWithChildren(orgId) {
        return axios.post('/organization/query_ex', {id: orgId})
    },
    async createEmployee(employee) {
        return axios.post('/employee/create', employee);
    },
    /**
     * 员工变更部门
     * @param employee
     * @return {Promise<axios.AxiosResponse<any>>}
     */
    async moveEmployee(moveEmployeePojo) {
        return axios.post('/employee/move', moveEmployeePojo);
    },
    async queryEmployee(employeeId) {
        return axios.post('/employee/query', {employeeId});
    },
    async deleteEmployee(employeeId, destroyIMUser = true) {
        return axios.post('/employee/delete', {employeeId, destroyIMUser});
    },
    async createOrganization(organization) {
        return axios.post('/organization/create', organization);
    },
    async updateOrganization(organizaiton) {
        return axios.post('/organization/update', organizaiton);
    },
    async setOrganizationManager(id, managerId) {
        return axios.post('/organization/set_manager', {id, managerId});
    },
    async deleteOrganization(organization) {
        return axios.post('/organization/delete', {id: organization.id})
    },

    /** 删除组织前检查：子部门数/直属员工数/是否允许删除/员工去向 */
    async queryOrganizationDeleteInfo(id) {
        return axios.post('/organization/delete_info', {id});
    },

    /** 未分配员工（没有任何有效组织关系，通常是历史删除组织遗留） */
    async queryUnassignedEmployees(page = 0, count = 20) {
        return axios.post('/employee/unassigned', {page, count});
    },
    async createOrganizationGroup(orgId, groupId) {
        return axios.post('/organization/create_group', {id: orgId, groupId: groupId});
    },
    async dismissOrganizationGroup(organization) {
        return axios.post('/organization/dismiss_group', {id: organization.id})
    },
    async repairOrganizationGroup(orgId) {
        return axios.post('/organization/repair_group', {id: orgId})
    },
    async udpatePwd(params) {
        return axios.post('/update_pwd', params)
    },
    async updateEmployee(employee) {
        return axios.post('/employee/update', employee);
    },
    async updateEmployeePassword(employeeId, password) {
        return axios.post('/employee/update_password', {employeeId, password});
    },
    async searchEmployee(organizationId, keyword = '', page = 0, count = 1000, root = false) {
        return axios.post('/employee/search', {organizationId, keyword, page, count, root});
    },

    /**
     * 今日使用情况：该部门（含所有子部门）的全部成员，在线在前、未登录在后
     * @param organizationId 部门ID
     * @param page 页码，从0开始
     * @param count 每页条数
     */
    async getTodayUsage(organizationId, page = 0, count = 20) {
        return axios.post('/usage/today', {organizationId, page, count});
    },

    /**
     * 导出「今日使用情况」CSV 文本（带 UTF-8 BOM，由前端落成 .csv 文件）
     * @param organizationId 部门ID
     */
    async exportTodayUsage(organizationId) {
        return axios.post('/usage/today/export', {organizationId});
    },

    downloadTemplateUrl() {
        return instance.defaults.baseURL + '/template';
    },

    uploadTemplateUrl() {
        return instance.defaults.baseURL + '/import';
    },

    async queryImportJob(jobId) {
        return axios.get('/import/' + jobId);
    },

    /** 导入预检错误明细（按行号定位） */
    async queryImportJobErrors(jobId, page = 0, count = 100) {
        return axios.get(`/import/${jobId}/errors?page=${page}&count=${count}`);
    },

    async getLogs(page = 0, count = 20) {
        return axios.post('/logs?page=' + page + '&count=' + count);
    },

    async clearLogs() {
        return axios.post('/logs/clear');
    },

    /**
     * 高管名单（连员工表返回姓名/手机/部门/职务等）
     */
    async listExecutives(companyId) {
        return axios.post('/executive/list', {companyId});
    },

    /**
     * 批量加入高管名单
     * @param employeeIds 员工 ID 数组
     */
    async addExecutives(companyId, employeeIds) {
        return axios.post('/executive/add', {companyId, employeeIds});
    },

    /**
     * 移出高管名单
     * @param employeeId 员工 ID
     */
    async deleteExecutive(companyId, employeeId) {
        return axios.post('/executive/delete', {companyId, employeeId});
    },

    // ------------------------------------------------------------------ 公司机器人
    async listCompanyRobots(companyId, page = 0, count = 20) {
        return axios.post('/admin/company_robots/list', {companyId, page, count});
    },

    /** 全量有序机器人ID（拖拽排序时用来拼出完整顺序） */
    async listCompanyRobotIds(companyId) {
        return axios.post('/admin/company_robots/ids', {companyId});
    },

    async addCompanyRobot(companyId, robotId) {
        return axios.post('/admin/company_robots/add', {companyId, robotId});
    },

    async deleteCompanyRobot(companyId, robotId) {
        return axios.post('/admin/company_robots/delete', {companyId, robotId});
    },

    async sortCompanyRobots(companyId, robotIds) {
        return axios.post('/admin/company_robots/sort', {companyId, robotIds});
    },

    // ------------------------------------------------------------------ 多公司 / 管理员
    async getAdminMe() {
        return axios.get('/admin/me');
    },

    async listAdmins() {
        return axios.post('/admin/admins/list');
    },

    async saveAdmin(payload) {
        return axios.post('/admin/admins/save', payload);
    },

    async setAdminScopes(payload) {
        return axios.post('/admin/admins/scopes', payload);
    },

    async resetAdminPassword(payload) {
        return axios.post('/admin/admins/reset_password', payload);
    },

    async deleteAdmin(payload) {
        return axios.post('/admin/admins/delete', payload);
    },

    async getClientVisibility() {
        return axios.get('/admin/config/client_visibility');
    },

    async setClientVisibility(payload) {
        return axios.post('/admin/config/client_visibility', payload);
    },

    async listCompanies() {
        return axios.get('/admin/companies');
    },

    async createCompany(payload) {
        return axios.post('/admin/companies/create', payload);
    },

    /** 移出部门：只处理该部门任职 */
    async removeFromDepartment(payload) {
        return axios.post('/employee/remove_department', payload);
    },

    /** 从本公司离职：只处理本公司任职 */
    async leaveCompany(payload) {
        return axios.post('/employee/leave_company', payload);
    },

    /** 跨公司调动（仅超级管理员） */
    async transferCompany(payload) {
        return axios.post('/employee/transfer_company', payload);
    },

    /** 客户端通讯录版本号 */
    async getOrgVersion() {
        return axios.get('/org_version');
    }
}
