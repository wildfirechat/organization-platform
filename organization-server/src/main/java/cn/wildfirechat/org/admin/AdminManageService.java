package cn.wildfirechat.org.admin;

import cn.wildfirechat.org.RestResult;
import cn.wildfirechat.org.config.SystemConfigService;
import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.*;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.shiro.DBSessionDao;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.codec.digest.DigestUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static cn.wildfirechat.org.RestResult.RestCode.*;

/**
 * 管理员账号与授权管理（仅超级管理员可调用，Shiro 已限制 /api/admin/admins/** 与 /api/admin/config/**）。
 */
@Service
public class AdminManageService {

    private static final Logger LOG = LoggerFactory.getLogger(AdminManageService.class);

    private static final Set<String> ALLOWED_ROLES = new HashSet<>(Arrays.asList(
            User.ROLE_SUPER_ADMIN, User.ROLE_ADMIN, User.ROLE_VIEWER));

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AdminScopeRepository adminScopeRepository;
    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;
    @Autowired
    private ScopeService scopeService;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private DBSessionDao dbSessionDao;

    /** 当前登录管理员信息（管理后台据此渲染菜单与范围） */
    public RestResult me() {
        User user = scopeService.currentAdmin();
        if (user == null) {
            return RestResult.error(ERROR_NOT_LOGIN);
        }
        AdminPojo pojo = convert(user);
        return RestResult.ok(pojo);
    }

    public RestResult listAdmins() {
        scopeService.requireSuperAdmin();
        List<User> users = userRepository.findAll();
        List<AdminPojo> result = new ArrayList<>();
        for (User user : users) {
            if (user.getRole() == null || !ALLOWED_ROLES.contains(user.getRole())) {
                continue;
            }
            result.add(convert(user));
        }
        result.sort(Comparator.comparing((AdminPojo p) -> p.role).thenComparing(p -> p.account));
        return RestResult.ok(result);
    }

    @Transactional
    public RestResult saveAdmin(AdminSaveRequest request) {
        User operator = scopeService.requireSuperAdmin();
        if (request == null || isBlank(request.account)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        String role = request.role == null ? User.ROLE_ADMIN : request.role;
        if (!ALLOWED_ROLES.contains(role)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<User> existing = userRepository.findByAccount(request.account);
        long now = System.currentTimeMillis();
        User user;
        if (existing.isPresent()) {
            user = existing.get();
            String oldRole = user.getRole();
            int newStatus = request.status == null ? user.getStatus() : request.status;
            if (newStatus != 0 && newStatus != 1) {
                return RestResult.error(ERROR_INVALID_PARAMETER);
            }
            // 最后一个可用超管保护
            boolean downgradeOrDisable = User.ROLE_SUPER_ADMIN.equals(oldRole)
                    && (!User.ROLE_SUPER_ADMIN.equals(role) || newStatus != 0);
            if (downgradeOrDisable && !canRemoveSuperAdmin(user.getAccount())) {
                return RestResult.error(ERROR_LAST_SUPER_ADMIN);
            }
            if (newStatus != 0 && user.getAccount().equals(operator.getAccount())) {
                return RestResult.error(ERROR_CANNOT_DELETE_SELF);
            }
            user.setRole(role);
            user.setStatus(newStatus);
            user.setMobile(isBlank(request.mobile) ? user.getMobile() : request.mobile);
            user.setEmail(isBlank(request.email) ? user.getEmail() : request.email);
            userRepository.save(user);
            if (newStatus != 0 || !Objects.equals(oldRole, role)) {
                kickSessions(user.getAccount());
            }
            if (!User.ROLE_ADMIN.equals(role)) {
                // 平台角色不需要范围授权
                adminScopeRepository.deleteByAdminAccount(user.getAccount());
            }
        } else {
            if (isBlank(request.password) || request.password.length() < 6) {
                return RestResult.error(ERROR_INVALID_PARAMETER);
            }
            user = new User();
            user.setAccount(request.account);
            user.setRole(role);
            user.setStatus(request.status == null ? 0 : request.status);
            user.setMobile(request.mobile);
            user.setEmail(request.email);
            String salt = UUID.randomUUID().toString();
            user.setSalt(salt);
            user.setPasswordMd5(hashPassword(request.password, salt));
            userRepository.save(user);
            now = System.currentTimeMillis();
            if (User.ROLE_ADMIN.equals(role) && request.scopes != null && !request.scopes.isEmpty()) {
                List<AdminScopeEntity> scopes = buildScopes(user.getAccount(), request.scopes, operator.getAccount(), now);
                adminScopeRepository.saveAll(scopes);
            }
            LOG.info("admin {} created by {}, role={}", user.getAccount(), operator.getAccount(), role);
        }
        return RestResult.ok(convert(user));
    }

    @Transactional
    public RestResult setAdminScopes(AdminSaveRequest request) {
        User operator = scopeService.requireSuperAdmin();
        if (request == null || isBlank(request.account)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<User> optional = userRepository.findByAccount(request.account);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        }
        User user = optional.get();
        if (!User.ROLE_ADMIN.equals(user.getRole())) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        long now = System.currentTimeMillis();
        List<AdminScopeEntity> scopes = request.scopes == null
                ? Collections.emptyList()
                : buildScopes(user.getAccount(), request.scopes, operator.getAccount(), now);
        adminScopeRepository.deleteByAdminAccount(user.getAccount());
        adminScopeRepository.saveAll(scopes);
        LOG.info("admin {} scopes updated by {}, count={}", user.getAccount(), operator.getAccount(), scopes.size());
        return RestResult.ok(convert(user));
    }

    @Transactional
    public RestResult resetPassword(AdminSaveRequest request) {
        scopeService.requireSuperAdmin();
        if (request == null || isBlank(request.account) || isBlank(request.password)
                || request.password.length() < 6) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<User> optional = userRepository.findByAccount(request.account);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        }
        User user = optional.get();
        String salt = UUID.randomUUID().toString();
        user.setSalt(salt);
        user.setPasswordMd5(hashPassword(request.password, salt));
        userRepository.save(user);
        // 重置密码后强制下线
        kickSessions(user.getAccount());
        return RestResult.ok(null);
    }

    @Transactional
    public RestResult deleteAdmin(AdminSaveRequest request) {
        User operator = scopeService.requireSuperAdmin();
        if (request == null || isBlank(request.account)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<User> optional = userRepository.findByAccount(request.account);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        }
        User user = optional.get();
        if (user.getAccount().equals(operator.getAccount())) {
            return RestResult.error(ERROR_CANNOT_DELETE_SELF);
        }
        if (User.ROLE_SUPER_ADMIN.equals(user.getRole()) && !canRemoveSuperAdmin(user.getAccount())) {
            return RestResult.error(ERROR_LAST_SUPER_ADMIN);
        }
        adminScopeRepository.deleteByAdminAccount(user.getAccount());
        userRepository.delete(user);
        kickSessions(user.getAccount());
        LOG.info("admin {} deleted by {}", user.getAccount(), operator.getAccount());
        return RestResult.ok(null);
    }

    public RestResult getClientVisibility() {
        scopeService.requireSuperAdmin();
        ClientVisibilityPojo pojo = new ClientVisibilityPojo();
        pojo.visibility = systemConfigService.getClientVisibility();
        pojo.orgVersion = systemConfigService.getOrgVersion();
        return RestResult.ok(pojo);
    }

    public RestResult setClientVisibility(ClientVisibilityPojo request) {
        scopeService.requireSuperAdmin();
        if (request == null || request.visibility == null) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        systemConfigService.setClientVisibility(request.visibility);
        ClientVisibilityPojo pojo = new ClientVisibilityPojo();
        pojo.visibility = systemConfigService.getClientVisibility();
        pojo.orgVersion = systemConfigService.getOrgVersion();
        LOG.info("client visibility set to {}", pojo.visibility);
        return RestResult.ok(pojo);
    }

    /** 当前管理员可见的公司（根组织），供后台公司切换 */
    public RestResult listCompanies() {
        ScopeContext scope = scopeService.requireAdminScope();
        List<OrganizationPojo> result = new ArrayList<>();
        for (Integer companyId : organizationTreeCache.roots()) {
            if (!scope.canViewCompany(companyId)) {
                continue;
            }
            OrganizationEntity entity = organizationTreeCache.node(companyId);
            if (entity == null) {
                continue;
            }
            OrganizationPojo pojo = new OrganizationPojo();
            pojo.id = entity.id;
            pojo.name = entity.name;
            pojo.parentId = entity.parentId;
            pojo.sort = entity.sort;
            pojo.description = entity.description;
            pojo.portraitUrl = entity.portraitUrl;
            pojo.tel = entity.tel;
            pojo.office = entity.office;
            result.add(pojo);
        }
        return RestResult.ok(result);
    }

    @Transactional
    public RestResult createCompany(CompanySaveRequest request) {
        User operator = scopeService.requireSuperAdmin();
        if (request == null || isBlank(request.name)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        long now = System.currentTimeMillis();
        OrganizationEntity entity = new OrganizationEntity();
        entity.name = request.name.trim();
        entity.description = request.description;
        entity.tel = request.tel;
        entity.office = request.office;
        entity.sort = request.sort == null ? 0 : request.sort;
        entity.parentId = 0;
        entity.orgType = OrganizationEntity.TYPE_COMPANY;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.createDt = now;
        entity.updateDt = now;
        organizationEntityRepository.save(entity);
        entity.companyId = entity.id;
        organizationEntityRepository.save(entity);
        organizationTreeCache.invalidate();
        systemConfigService.bumpOrgVersion();
        LOG.info("company {} created by {}", entity.name, operator.getAccount());
        return RestResult.ok(entity.id);
    }

    /** 是否允许移除/停用该超管的可用性（必须至少保留一名可用超管） */
    private boolean canRemoveSuperAdmin(String account) {
        long enabledSuperAdmins = userRepository.countByRoleAndStatus(User.ROLE_SUPER_ADMIN, 0);
        if (enabledSuperAdmins > 1) {
            return true;
        }
        Optional<User> optional = userRepository.findByAccount(account);
        return optional.isPresent() && optional.get().getStatus() != 0;
    }

    private void kickSessions(String account) {
        try {
            int count = dbSessionDao.deleteSessionsByPrincipal(account);
            if (count > 0) {
                LOG.info("kicked {} sessions of account {}", count, account);
            }
        } catch (Exception e) {
            LOG.warn("kick sessions failed for account {}: {}", account, e.getMessage());
        }
    }

    private List<AdminScopeEntity> buildScopes(String account, List<AdminScopeInput> inputs,
                                               String creator, long now) {
        List<AdminScopeEntity> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AdminScopeInput input : inputs) {
            if (input == null || input.organizationId <= 0) {
                continue;
            }
            OrganizationEntity organization = organizationTreeCache.node(input.organizationId);
            if (organization == null) {
                throw new ScopeDeniedException("organization not exist: " + input.organizationId);
            }
            boolean companyNode = organizationTreeCache.isCompany(input.organizationId);
            String scopeType = companyNode ? AdminScopeEntity.TYPE_COMPANY : AdminScopeEntity.TYPE_DEPARTMENT;
            String key = scopeType + ":" + input.organizationId;
            if (!seen.add(key)) {
                continue;
            }
            AdminScopeEntity entity = new AdminScopeEntity();
            entity.adminAccount = account;
            entity.scopeType = scopeType;
            entity.organizationId = input.organizationId;
            entity.includeChildren = companyNode || input.includeChildren == null || input.includeChildren;
            entity.creator = creator;
            entity.createDt = now;
            result.add(entity);
        }
        return result;
    }

    private AdminPojo convert(User user) {
        AdminPojo pojo = new AdminPojo();
        pojo.account = user.getAccount();
        pojo.role = user.getRole();
        pojo.status = user.getStatus();
        pojo.mobile = user.getMobile();
        pojo.email = user.getEmail();
        pojo.superAdmin = user.isSuperAdmin();
        pojo.readOnly = user.isViewer();
        if (User.ROLE_ADMIN.equals(user.getRole())) {
            for (AdminScopeEntity scope : adminScopeRepository.findByAdminAccount(user.getAccount())) {
                AdminScopePojo scopePojo = new AdminScopePojo();
                scopePojo.scopeType = scope.scopeType;
                scopePojo.organizationId = scope.organizationId;
                scopePojo.includeChildren = scope.includeChildren;
                OrganizationEntity organization = organizationTreeCache.node(scope.organizationId);
                if (organization != null) {
                    scopePojo.organizationName = organization.name;
                    scopePojo.companyNode = organization.parentId == 0;
                    int companyId = organizationTreeCache.companyOf(scope.organizationId);
                    scopePojo.companyId = companyId;
                    OrganizationEntity company = organizationTreeCache.node(companyId);
                    scopePojo.companyName = company == null ? null : company.name;
                }
                pojo.scopes.add(scopePojo);
            }
        }
        return pojo;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String hashPassword(String password, String salt) {
        return new Base64().encodeToString(
                DigestUtils.getDigest("MD5").digest((password + salt).getBytes(StandardCharsets.UTF_8)));
    }
}
