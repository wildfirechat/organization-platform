package cn.wildfirechat.org.admin;

import cn.wildfirechat.org.RestResult;
import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.pojo.AdminSaveRequest;
import cn.wildfirechat.org.pojo.ClientVisibilityPojo;
import cn.wildfirechat.org.pojo.CompanySaveRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * 管理后台接口：管理员账号与授权（仅超级管理员）、公司、客户端设置。
 *
 * <p>Shiro 已对 /api/admin/** 做角色级限制；本类只做参数与异常处理，
 * 数据范围校验统一在 Service 层 {@code ScopeService} 完成。
 */
@RestController
@RequestMapping(value = "/api/admin/")
public class AdminController {

    private static final Logger LOG = LoggerFactory.getLogger(AdminController.class);

    @Autowired
    private AdminManageService adminManageService;

    @ResponseBody
    @ExceptionHandler(ScopeDeniedException.class)
    public Object handleScopeDenied(ScopeDeniedException e) {
        LOG.warn("admin scope denied: {}", e.getMessage());
        return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
    }

    @ResponseBody
    @ExceptionHandler(Exception.class)
    public Object handleException(Exception e) {
        LOG.error("handleException: {}", e.getLocalizedMessage(), e);
        return RestResult.error(RestResult.RestCode.ERROR_SERVER_ERROR);
    }

    @GetMapping(value = "me", produces = "application/json;charset=UTF-8")
    public Object me() {
        LOG.info("Request: admin me");
        return adminManageService.me();
    }

    @PostMapping(value = "admins/list", produces = "application/json;charset=UTF-8")
    public Object listAdmins() {
        LOG.info("Request: admin listAdmins");
        return adminManageService.listAdmins();
    }

    @PostMapping(value = "admins/save", produces = "application/json;charset=UTF-8")
    public Object saveAdmin(@RequestBody AdminSaveRequest request) {
        LOG.info("Request: admin saveAdmin, account: {}", request == null ? null : request.account);
        return adminManageService.saveAdmin(request);
    }

    @PostMapping(value = "admins/scopes", produces = "application/json;charset=UTF-8")
    public Object setAdminScopes(@RequestBody AdminSaveRequest request) {
        LOG.info("Request: admin setAdminScopes, account: {}", request == null ? null : request.account);
        return adminManageService.setAdminScopes(request);
    }

    @PostMapping(value = "admins/reset_password", produces = "application/json;charset=UTF-8")
    public Object resetPassword(@RequestBody AdminSaveRequest request) {
        LOG.info("Request: admin resetPassword, account: {}", request == null ? null : request.account);
        return adminManageService.resetPassword(request);
    }

    @PostMapping(value = "admins/delete", produces = "application/json;charset=UTF-8")
    public Object deleteAdmin(@RequestBody AdminSaveRequest request) {
        LOG.info("Request: admin deleteAdmin, account: {}", request == null ? null : request.account);
        return adminManageService.deleteAdmin(request);
    }

    @GetMapping(value = "config/client_visibility", produces = "application/json;charset=UTF-8")
    public Object getClientVisibility() {
        LOG.info("Request: getClientVisibility");
        return adminManageService.getClientVisibility();
    }

    @PostMapping(value = "config/client_visibility", produces = "application/json;charset=UTF-8")
    public Object setClientVisibility(@RequestBody ClientVisibilityPojo request) {
        LOG.info("Request: setClientVisibility, visibility: {}", request == null ? null : request.visibility);
        return adminManageService.setClientVisibility(request);
    }

    @GetMapping(value = "companies", produces = "application/json;charset=UTF-8")
    public Object listCompanies() {
        LOG.info("Request: listCompanies");
        return adminManageService.listCompanies();
    }

    @PostMapping(value = "companies/create", produces = "application/json;charset=UTF-8")
    public Object createCompany(@RequestBody CompanySaveRequest request) {
        LOG.info("Request: createCompany, name: {}", request == null ? null : request.name);
        return adminManageService.createCompany(request);
    }
}
