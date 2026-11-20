package cn.wildfirechat.org.scope;

import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.subject.Subject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 统一的数据范围解析与校验。
 *
 * <p>原则：
 * <ul>
 *   <li>默认拒绝：未授权公司/部门/人员一律拒绝；</li>
 *   <li>范围动态展开：授权只存组织 ID，请求时按当前组织树展开，自动包含未来新增的下级部门；</li>
 *   <li>服务端强制：所有 Controller 之外，业务层再校验一次。</li>
 * </ul>
 */
@Service
public class ScopeService {

    private static final Logger LOG = LoggerFactory.getLogger(ScopeService.class);

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AdminScopeRepository adminScopeRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private SystemConfigRepository systemConfigRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;

    /**
     * 异步任务（如 Excel 导入）没有 Shiro 登录上下文，提交任务时把解析好的范围带过来，
     * 避免异步线程里做权限判断时拿不到主体。
     */
    private static final ThreadLocal<ScopeContext> THREAD_SCOPE = new ThreadLocal<>();

    public static void setThreadScope(ScopeContext scope) {
        THREAD_SCOPE.set(scope);
    }

    public static void clearThreadScope() {
        THREAD_SCOPE.remove();
    }

    public enum PrincipalType {ANONYMOUS, ADMIN, CLIENT}

    public PrincipalType principalType() {
        try {
            Subject subject = SecurityUtils.getSubject();
            if (subject == null || !subject.isAuthenticated()) {
                return PrincipalType.ANONYMOUS;
            }
            Object principal = subject.getPrincipal();
            if (!(principal instanceof String)) {
                return PrincipalType.ANONYMOUS;
            }
            String account = (String) principal;
            if (userRepository.findByAccount(account).isPresent()) {
                return PrincipalType.ADMIN;
            }
            return account.isEmpty() ? PrincipalType.ANONYMOUS : PrincipalType.CLIENT;
        } catch (Exception e) {
            return PrincipalType.ANONYMOUS;
        }
    }

    public String currentAccount() {
        try {
            Subject subject = SecurityUtils.getSubject();
            if (subject != null && subject.isAuthenticated() && subject.getPrincipal() instanceof String) {
                return (String) subject.getPrincipal();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 当前登录管理员；不是管理员账号返回 null */
    public User currentAdmin() {
        String account = currentAccount();
        if (account == null) {
            return null;
        }
        return userRepository.findByAccount(account).orElse(null);
    }

    public ScopeContext requireAdminScope() {
        ScopeContext threadScope = THREAD_SCOPE.get();
        if (threadScope != null) {
            return threadScope;
        }
        User user = currentAdmin();
        if (user == null) {
            throw new ScopeDeniedException("not an admin account");
        }
        return adminScope(user);
    }

    /** 当前管理员必须可写（只读管理员 viewer 不能写） */
    public ScopeContext requireWritableAdmin() {
        ScopeContext scope = requireAdminScope();
        if (scope.isReadOnly()) {
            throw new ScopeDeniedException("read only admin");
        }
        return scope;
    }

    public User requireSuperAdmin() {
        User user = currentAdmin();
        if (user == null || !user.isSuperAdmin()) {
            throw new ScopeDeniedException("super admin required");
        }
        return user;
    }

    /** 解析指定管理员账号的范围（异步导入等没有登录上下文的场景使用） */
    public ScopeContext adminScopeOf(String account) {
        if (account == null) {
            return ScopeContext.empty();
        }
        return userRepository.findByAccount(account).map(this::adminScope).orElse(ScopeContext.empty());
    }

    public ScopeContext adminScope(User user) {
        if (user == null || !user.isEnabled()) {
            return ScopeContext.empty();
        }
        if (user.isSuperAdmin()) {
            return ScopeContext.platform(false);
        }
        if (user.isViewer()) {
            return ScopeContext.platform(true);
        }
        List<AdminScopeEntity> scopes = adminScopeRepository.findByAdminAccount(user.getAccount());
        Set<Integer> managedOrgIds = new HashSet<>();
        Set<Integer> visibleOrgIds = new HashSet<>();
        Set<Integer> managedCompanyIds = new HashSet<>();
        Set<Integer> visibleCompanyIds = new HashSet<>();
        for (AdminScopeEntity scope : scopes) {
            int orgId = scope.organizationId;
            if (!organizationTreeCache.exists(orgId)) {
                LOG.warn("admin {} has dangling scope to organization {}, ignored", user.getAccount(), orgId);
                continue;
            }
            visibleOrgIds.addAll(organizationTreeCache.ancestors(orgId));
            boolean companyNode = organizationTreeCache.isCompany(orgId);
            boolean includeChildren = companyNode || scope.includeChildren
                    || AdminScopeEntity.TYPE_COMPANY.equals(scope.scopeType);
            if (includeChildren) {
                Set<Integer> subtree = organizationTreeCache.subtree(orgId);
                managedOrgIds.addAll(subtree);
                visibleOrgIds.addAll(subtree);
            } else {
                managedOrgIds.add(orgId);
                visibleOrgIds.add(orgId);
            }
            int companyId = organizationTreeCache.companyOf(orgId);
            if (companyId > 0) {
                visibleCompanyIds.add(companyId);
                if (companyNode) {
                    managedCompanyIds.add(companyId);
                }
            }
        }
        return ScopeContext.of(false, managedOrgIds, visibleOrgIds, managedCompanyIds, visibleCompanyIds);
    }

    /**
     * 读接口的范围：管理员 = 管理范围（祖先只读），客户端 = 可见性（按公司整体可见）。
     */
    public ReadScope resolveReadScope() {
        PrincipalType type = principalType();
        if (type == PrincipalType.ADMIN) {
            User user = currentAdmin();
            if (user == null) {
                throw new ScopeDeniedException("admin account not found");
            }
            return readScopeOf(adminScope(user));
        }
        if (type == PrincipalType.CLIENT) {
            String employeeId = currentAccount();
            return readScopeOf(clientVisibility(employeeId));
        }
        throw new ScopeDeniedException("anonymous");
    }

    /** 管理范围 → 读接口范围：祖先可导航但不可读成员，跨组织查询限定在可管理组织内 */
    public static ReadScope readScopeOf(ScopeContext scope) {
        if (scope.isPlatformAdmin()) {
            return ReadScope.all();
        }
        return ReadScope.of(scope.getVisibleOrgIds(), scope.getManagedOrgIds(), scope.getManagedOrgIds());
    }

    /** 客户端可见性 → 读接口范围：可见公司内的组织全部可读 */
    public static ReadScope readScopeOf(ClientVisibility visibility) {
        if (visibility.isAll()) {
            return ReadScope.all();
        }
        return ReadScope.of(visibility.getOrgIds(), visibility.getOrgIds(), visibility.getOrgIds());
    }

    public ClientVisibility clientVisibility(String employeeId) {
        String mode = configValue(SystemConfigEntity.KEY_CLIENT_VISIBILITY, SystemConfigEntity.VISIBILITY_ALL);
        if (!SystemConfigEntity.VISIBILITY_OWN_COMPANY.equals(mode)) {
            return ClientVisibility.all();
        }
        List<Integer> companyIds = employmentRepository.findActiveCompanyIds(employeeId);
        Set<Integer> orgIds = new HashSet<>();
        for (Integer companyId : companyIds) {
            if (companyId != null && companyId > 0) {
                orgIds.addAll(organizationTreeCache.subtree(companyId));
            }
        }
        return ClientVisibility.of(new HashSet<>(companyIds), orgIds);
    }

    public void requireManageOrg(int orgId) {
        ScopeContext scope = requireWritableAdmin();
        if (!scope.canManageOrg(orgId)) {
            throw new ScopeDeniedException("manage organization denied: " + orgId);
        }
    }

    public void requireViewOrg(int orgId) {
        ScopeContext scope = requireAdminScope();
        if (!scope.canViewOrg(orgId)) {
            throw new ScopeDeniedException("view organization denied: " + orgId);
        }
    }

    public void requireManageCompany(int companyId) {
        ScopeContext scope = requireWritableAdmin();
        if (!scope.canManageCompany(companyId)) {
            throw new ScopeDeniedException("manage company denied: " + companyId);
        }
    }

    /** 管理员必须能管理该员工（至少一条部门任职在其可管理组织内） */
    public void requireManageEmployee(String employeeId) {
        ScopeContext scope = requireWritableAdmin();
        List<EmploymentDeptEntity> depts = employmentDeptRepository
                .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE);
        for (EmploymentDeptEntity dept : depts) {
            if (scope.canManageOrg(dept.departmentId)) {
                return;
            }
        }
        throw new ScopeDeniedException("manage employee denied: " + employeeId);
    }

    /** 管理员能否管理该员工（用于“全局资料是否只读”的判定，不抛异常） */
    public boolean canManageEmployee(ScopeContext scope, String employeeId) {
        List<EmploymentDeptEntity> depts = employmentDeptRepository
                .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE);
        for (EmploymentDeptEntity dept : depts) {
            if (scope.canManageOrg(dept.departmentId)) {
                return true;
            }
        }
        return false;
    }

    /** 员工是否仍有一家以上公司的有效任职（离职后是否删除 IM 用户的判据） */
    public boolean hasActiveEmployment(String employeeId) {
        return employmentRepository.countActiveByEmployee(employeeId) > 0;
    }

    /**
     * 全局个人资料是否可以编辑：
     * 超管可以；普通管理员只有在“该员工仅在一家公司有效任职，且这家公司在其管理公司范围内”时才可以。
     */
    public boolean canEditGlobalProfile(ScopeContext scope, String employeeId) {
        if (scope.isPlatformAdmin()) {
            return !scope.isReadOnly();
        }
        List<Integer> companies = employmentRepository.findActiveCompanyIds(employeeId);
        if (companies.size() != 1) {
            return false;
        }
        return scope.canManageCompany(companies.get(0));
    }

    public String configValue(String key, String defaultValue) {
        return systemConfigRepository.findById(key)
                .map(entity -> entity.configValue == null ? defaultValue : entity.configValue)
                .orElse(defaultValue);
    }

    public long orgVersion() {
        try {
            return Long.parseLong(configValue(SystemConfigEntity.KEY_CLIENT_ORG_VERSION, "1"));
        } catch (NumberFormatException e) {
            return 1L;
        }
    }
}
