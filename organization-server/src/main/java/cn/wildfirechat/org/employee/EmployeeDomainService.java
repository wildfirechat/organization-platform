package cn.wildfirechat.org.employee;

import cn.wildfirechat.common.ErrorCode;
import cn.wildfirechat.org.RestResult;
import cn.wildfirechat.org.config.SystemConfigService;
import cn.wildfirechat.org.exception.IMServerException;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.CreateEmployeeResult;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.secondary.jpa.UserPassword;
import cn.wildfirechat.org.secondary.jpa.UserPasswordRepository;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import cn.wildfirechat.pojos.InputOutputUserInfo;
import cn.wildfirechat.pojos.OutputCreateUser;
import cn.wildfirechat.pojos.PojoGroupMember;
import cn.wildfirechat.proto.ProtoConstants;
import cn.wildfirechat.sdk.GroupAdmin;
import cn.wildfirechat.sdk.UserAdmin;
import cn.wildfirechat.sdk.model.IMResult;
import com.qiniu.util.StringUtils;
import org.apache.shiro.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;

import static cn.wildfirechat.org.RestResult.RestCode.*;

/**
 * 员工与任职写操作。
 *
 * <p>把员工相关的高频写路径（新增/关联、修改、调部门、移出部门、本公司离职、全局删除、改密码）
 * 从 ServiceImpl 中拆出来，统一处理：
 * <ul>
 *   <li>管理范围校验；</li>
 *   <li>全局个人资料与公司内任职字段分离（t_employee vs t_employment）；</li>
 *   <li>多公司任职的软删与 IM 用户生命周期；</li>
 *   <li>t_relationship 由部门任职派生（重建式同步，避免历史脏关系累积）。</li>
 * </ul>
 */
@Service
public class EmployeeDomainService {

    private static final Logger LOG = LoggerFactory.getLogger(EmployeeDomainService.class);

    @Value("${im.admin_id}")
    private String mAdminId;

    @Value("${organization.sync_user_mobile:true}")
    private boolean syncUserMobile;

    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;
    @Autowired
    private ExecutiveRepository executiveRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;
    @Autowired
    private ScopeService scopeService;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired(required = false)
    private UserPasswordRepository userPasswordRepository;

    // ------------------------------------------------------------------ 新增 / 关联

    @Transactional
    public RestResult create(EmployeePojo pojo) throws Exception {
        if (pojo == null || pojo.organizationId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<OrganizationEntity> targetOptional = organizationEntityRepository.findById(pojo.organizationId);
        if (!targetOptional.isPresent()) {
            return RestResult.error(ERROR_ORGANIZATION_NOT_EXIST);
        }
        OrganizationEntity target = targetOptional.get();
        if (target.status != OrganizationEntity.STATUS_NORMAL) {
            return RestResult.error(ERROR_ORGANIZATION_DISABLED);
        }
        scopeService.requireManageOrg(target.id);
        int companyId = organizationTreeCache.companyOf(target.id);
        if (companyId <= 0) {
            return RestResult.error(ERROR_ORGANIZATION_NOT_EXIST);
        }

        EmployeeEntity byId = isBlank(pojo.employeeId) ? null
                : employeeEntityRepository.findById(pojo.employeeId).orElse(null);
        EmployeeEntity byMobile = isBlank(pojo.mobile) ? null
                : employeeEntityRepository.findByMobile(pojo.mobile).orElse(null);
        if (byId != null && byMobile != null && !byId.employeeId.equals(byMobile.employeeId)) {
            return RestResult.error(ERROR_DATA_CONFLICT);
        }
        // 邮箱允许重复，不再作为关联已有人员的匹配依据
        EmployeeEntity matched = byId != null ? byId : byMobile;
        long now = System.currentTimeMillis();
        if (matched != null) {
            return linkExisting(matched, pojo, target, companyId, now);
        }
        return createNew(pojo, target, companyId, now);
    }

    /** 新建全局人员：创建 IM 用户、t_employee 全局资料、本公司任职与部门任职 */
    private RestResult createNew(EmployeePojo pojo, OrganizationEntity target, int companyId, long now) throws Exception {
        String employeeId = createOrUpdateImUser(pojo);

        EmployeeEntity entity = new EmployeeEntity();
        entity.employeeId = employeeId;
        entity.name = pojo.name;
        entity.mobile = pojo.mobile;
        entity.email = pojo.email;
        entity.gender = pojo.gender;
        entity.portraitUrl = pojo.portraitUrl;
        // 旧列保留做回滚镜像，读路径已改为从 t_employment 组装
        entity.organizationId = target.id;
        entity.title = pojo.title;
        entity.level = pojo.level;
        entity.jobNumber = pojo.jobNumber;
        entity.joinTime = pojo.joinTime;
        entity.type = pojo.type;
        entity.office = pojo.office;
        entity.ext = pojo.ext;
        entity.city = pojo.city;
        entity.sort = pojo.sort;
        entity.createDt = now;
        entity.updateDt = now;
        employeeEntityRepository.save(entity);

        upsertEmployment(pojo, employeeId, companyId, true, now, true);
        upsertEmploymentDept(employeeId, companyId, target.id, true, pojo.sort, now);
        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        if (!isBlank(pojo.password)) {
            saveUserPassword(employeeId, pojo.password);
        }
        systemConfigService.bumpOrgVersion();
        CreateEmployeeResult result = new CreateEmployeeResult();
        result.employeeId = employeeId;
        LOG.info("employee {} created/company {}", employeeId, companyId);
        return RestResult.ok(result);
    }

    /** 关联已有人员：只建本公司任职，不改全局资料、不改 IM 资料、不覆盖密码 */
    private RestResult linkExisting(EmployeeEntity employee, EmployeePojo pojo, OrganizationEntity target,
                                    int companyId, long now) {
        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId(employee.employeeId, companyId).orElse(null);
        boolean needEmployment = employment == null || employment.status != EmploymentEntity.STATUS_ACTIVE;
        if (needEmployment || hasEmploymentInfo(pojo)) {
            // 新建任职，或导入/编辑明确带入了公司内任职字段时更新本公司任职信息；
            // 只做“关联”而没有带任职字段的调用不会覆盖原有任职信息。
            upsertEmployment(pojo, employee.employeeId, companyId, true, now, true);
        }
        upsertEmploymentDept(employee.employeeId, companyId, target.id, needEmployment, pojo.sort, now);
        SyncResult sync = syncRelationships(employee.employeeId);
        syncGroups(employee.employeeId, sync);
        refreshPrimaryMirror(employee.employeeId);
        systemConfigService.bumpOrgVersion();
        CreateEmployeeResult result = new CreateEmployeeResult();
        result.employeeId = employee.employeeId;
        LOG.info("existing employee {} linked to company {} department {}", employee.employeeId, companyId, target.id);
        return RestResult.ok(result);
    }

    // ------------------------------------------------------------------ 修改

    @Transactional
    public RestResult update(EmployeePojo pojo) throws Exception {
        if (pojo == null || isBlank(pojo.employeeId)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<EmployeeEntity> optional = employeeEntityRepository.findById(pojo.employeeId);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        scopeService.requireManageEmployee(pojo.employeeId);
        ScopeContext scope = scopeService.requireWritableAdmin();
        EmployeeEntity entity = optional.get();

        int companyId = resolveCompanyId(pojo, entity);
        if (companyId <= 0) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }
        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId(entity.employeeId, companyId).orElse(null);
        if (employment == null || employment.status != EmploymentEntity.STATUS_ACTIVE) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }

        boolean globalChanged = !isEqual(pojo.name, entity.name)
                || !isEqual(pojo.mobile, entity.mobile)
                || !isEqual(pojo.email, entity.email)
                || (pojo.gender != 0 && pojo.gender != entity.gender)
                || !isEqual(pojo.portraitUrl, entity.portraitUrl);
        if (globalChanged) {
            if (!scopeService.canEditGlobalProfile(scope, entity.employeeId)) {
                LOG.warn("update employee {} rejected: global profile is read only for this admin", entity.employeeId);
                return RestResult.error(ERROR_NO_RIGHT);
            }
            updateImUser(pojo);
            entity.name = pojo.name;
            entity.mobile = pojo.mobile;
            entity.email = pojo.email;
            entity.gender = pojo.gender;
            entity.portraitUrl = pojo.portraitUrl;
        }

        // 公司内任职字段
        long now = System.currentTimeMillis();
        employment.title = pojo.title;
        employment.level = pojo.level;
        employment.jobNumber = pojo.jobNumber;
        employment.joinTime = pojo.joinTime;
        employment.type = pojo.type;
        employment.office = pojo.office;
        employment.ext = pojo.ext;
        employment.city = pojo.city;
        employment.updateDt = now;
        employmentRepository.save(employment);

        // 旧列镜像（回滚/直连数据库排查用）
        entity.title = pojo.title;
        entity.level = pojo.level;
        entity.jobNumber = pojo.jobNumber;
        entity.joinTime = pojo.joinTime;
        entity.type = pojo.type;
        entity.office = pojo.office;
        entity.ext = pojo.ext;
        entity.city = pojo.city;
        entity.updateDt = now;
        employeeEntityRepository.save(entity);
        systemConfigService.bumpOrgVersion();
        return RestResult.ok(null);
    }

    // ------------------------------------------------------------------ 调整部门

    /**
     * 删除部门时处理该部门成员：
     * - 员工在本公司还有其它部门任职 → 只移除本部门关系，保留其它部门；
     * - 员工在本公司没有其它部门 → 把任职移动到上级部门（保留雇佣关系、IM 用户不变）；
     * 与“移出部门”不同，这里不会结束公司任职、不会删除 IM 用户。
     */
    @Transactional
    public RestResult moveToParentOnDepartmentDelete(String employeeId, int departmentId, int parentDepartmentId) {
        int companyId = organizationTreeCache.companyOf(departmentId);
        if (companyId <= 0 || organizationTreeCache.companyOf(parentDepartmentId) != companyId) {
            return RestResult.error(ERROR_ORGANIZATION_NOT_EXIST);
        }
        EmploymentDeptId id = new EmploymentDeptId(employeeId, departmentId);
        Optional<EmploymentDeptEntity> optional = employmentDeptRepository.findById(id);
        if (!optional.isPresent() || optional.get().status != EmploymentDeptEntity.STATUS_ACTIVE) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }
        long now = System.currentTimeMillis();
        EmploymentDeptEntity deleted = optional.get();
        boolean wasPrimary = deleted.isPrimary;
        deleted.status = EmploymentDeptEntity.STATUS_LEFT;
        deleted.isPrimary = false;
        deleted.updateDt = now;
        employmentDeptRepository.save(deleted);

        boolean hasSameCompanyOtherDepartment = false;
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
            if (dept.departmentId != departmentId) {
                hasSameCompanyOtherDepartment = true;
                break;
            }
        }
        if (hasSameCompanyOtherDepartment) {
            // 本公司还有其它部门：只需要保证主部门存在
            ensurePrimaryDepartment(employeeId, companyId, now);
        } else {
            // 本公司已无其它部门：任职移动到上级部门，保持在职
            ensureEmployment(employeeId, companyId, now);
            upsertEmploymentDept(employeeId, companyId, parentDepartmentId, true, deleted.sort, now);
        }
        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        systemConfigService.bumpOrgVersion();
        return RestResult.ok(null);
    }


    @Transactional
    public RestResult move(String employeeId, List<Integer> organizations) throws Exception {
        if (isBlank(employeeId) || organizations == null || organizations.isEmpty()) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<EmployeeEntity> optional = employeeEntityRepository.findById(employeeId);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        scopeService.requireManageEmployee(employeeId);
        ScopeContext scope = scopeService.requireWritableAdmin();

        Set<Integer> targetSet = new LinkedHashSet<>();
        Set<Integer> companies = new HashSet<>();
        for (Integer orgId : organizations) {
            if (orgId == null || orgId <= 0) {
                continue;
            }
            int companyId = organizationTreeCache.companyOf(orgId);
            if (companyId <= 0) {
                return RestResult.error(ERROR_ORGANIZATION_NOT_EXIST);
            }
            companies.add(companyId);
            targetSet.add(orgId);
        }
        if (targetSet.isEmpty()) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (companies.size() > 1) {
            return RestResult.result(ERROR_INVALID_PARAMETER, "一次只能调整同一家公司内的部门，跨公司调动请使用跨公司调动");
        }
        int companyId = companies.iterator().next();
        if (!scope.isPlatformAdmin()) {
            // 目标部门必须可管理；被移除的旧部门也必须可管理，避免动到范围外关系
            for (Integer orgId : targetSet) {
                if (!scope.canManageOrg(orgId)) {
                    LOG.warn("move employee {} rejected: target org {} out of scope", employeeId, orgId);
                    return RestResult.error(ERROR_NO_RIGHT);
                }
            }
            for (EmploymentDeptEntity current : employmentDeptRepository
                    .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
                if (!targetSet.contains(current.departmentId) && !scope.canManageOrg(current.departmentId)) {
                    LOG.warn("move employee {} rejected: remove org {} out of scope", employeeId, current.departmentId);
                    return RestResult.error(ERROR_NO_RIGHT);
                }
            }
        }

        long now = System.currentTimeMillis();
        ensureEmployment(employeeId, companyId, now);
        List<EmploymentDeptEntity> currentDepts = employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE);
        for (EmploymentDeptEntity current : currentDepts) {
            if (!targetSet.contains(current.departmentId)) {
                current.status = EmploymentDeptEntity.STATUS_LEFT;
                current.isPrimary = false;
                current.updateDt = now;
                employmentDeptRepository.save(current);
            }
        }
        boolean primaryExists = false;
        for (EmploymentDeptEntity current : currentDepts) {
            if (targetSet.contains(current.departmentId) && current.isPrimary) {
                primaryExists = true;
                break;
            }
        }
        int sort = 0;
        boolean primaryAssigned = primaryExists;
        for (Integer departmentId : targetSet) {
            boolean primary = !primaryAssigned;
            upsertEmploymentDept(employeeId, companyId, departmentId, primary, sort++, now);
            if (primary) {
                primaryAssigned = true;
            }
        }
        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        systemConfigService.bumpOrgVersion();
        return RestResult.ok(null);
    }

    // ------------------------------------------------------------------ 移出部门 / 本公司离职

    @Transactional
    public RestResult removeFromDepartment(String employeeId, int departmentId) {
        if (isBlank(employeeId) || departmentId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (!employeeEntityRepository.findById(employeeId).isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        scopeService.requireManageOrg(departmentId);
        EmploymentDeptId id = new EmploymentDeptId(employeeId, departmentId);
        Optional<EmploymentDeptEntity> optional = employmentDeptRepository.findById(id);
        if (!optional.isPresent() || optional.get().status != EmploymentDeptEntity.STATUS_ACTIVE) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }
        long now = System.currentTimeMillis();
        EmploymentDeptEntity dept = optional.get();
        dept.status = EmploymentDeptEntity.STATUS_LEFT;
        dept.isPrimary = false;
        dept.updateDt = now;
        employmentDeptRepository.save(dept);
        ensurePrimaryDepartment(employeeId, dept.companyId, now);

        // 移出该公司最后一个部门时，视为该公司已无实际任职：软删雇佣关系；
        // 若全公司都没有有效任职，按离职规则自动删除 IM 用户。
        boolean companyLeft = false;
        if (employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, dept.companyId, EmploymentDeptEntity.STATUS_ACTIVE)
                .isEmpty()) {
            Optional<EmploymentEntity> employment = employmentRepository
                    .findByEmployeeIdAndCompanyId(employeeId, dept.companyId);
            if (employment.isPresent() && employment.get().status == EmploymentEntity.STATUS_ACTIVE) {
                EmploymentEntity entity = employment.get();
                entity.status = EmploymentEntity.STATUS_LEFT;
                entity.endDt = now;
                entity.updateDt = now;
                employmentRepository.save(entity);
                companyLeft = true;
            }
        }

        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        systemConfigService.bumpOrgVersion();
        LOG.info("employee {} removed from department {}, company left: {}", employeeId, departmentId, companyLeft);

        if (companyLeft && !scopeService.hasActiveEmployment(employeeId)) {
            try {
                destroyImUser(employeeId);
            } catch (Exception e) {
                LOG.error("employee {} has no active employment but IM user destroy failed: {}",
                        employeeId, e.getMessage(), e);
                return RestResult.result(ERROR_IM_SERVER_ERROR,
                        "已移出该公司最后一个部门，但 IM 用户删除失败，请稍后重试或联系超级管理员");
            }
        }
        return RestResult.ok(null);
    }

    /**
     * 从本公司离职：只处理本公司的任职关系，不影响其他公司；无任何有效任职时自动删除 IM 用户。
     */
    @Transactional
    public RestResult leaveCompany(String employeeId, int companyId) throws Exception {
        if (isBlank(employeeId) || companyId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (!employeeEntityRepository.findById(employeeId).isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        scopeService.requireManageCompany(companyId);
        Optional<EmploymentEntity> optional = employmentRepository
                .findByEmployeeIdAndCompanyId(employeeId, companyId);
        if (!optional.isPresent() || optional.get().status != EmploymentEntity.STATUS_ACTIVE) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }
        long now = System.currentTimeMillis();
        EmploymentEntity employment = optional.get();
        employment.status = EmploymentEntity.STATUS_LEFT;
        employment.endDt = now;
        employment.updateDt = now;
        employmentRepository.save(employment);
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
            dept.status = EmploymentDeptEntity.STATUS_LEFT;
            dept.isPrimary = false;
            dept.updateDt = now;
            employmentDeptRepository.save(dept);
        }
        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        systemConfigService.bumpOrgVersion();

        boolean imDeleted = true;
        String imErrorMessage = null;
        if (!scopeService.hasActiveEmployment(employeeId)) {
            try {
                destroyImUser(employeeId);
            } catch (Exception e) {
                imDeleted = false;
                imErrorMessage = e.getMessage();
                LOG.error("employee {} left all companies but IM user destroy failed: {}", employeeId, e.getMessage(), e);
            }
        }
        LOG.info("employee {} left company {}, remaining active employment: {}",
                employeeId, companyId, scopeService.hasActiveEmployment(employeeId));
        if (!imDeleted) {
            return RestResult.result(ERROR_IM_SERVER_ERROR,
                    "本公司离职已完成，但 IM 用户删除失败，请稍后重试或联系超级管理员：" + imErrorMessage);
        }
        return RestResult.ok(null);
    }

    /** 跨公司调动（仅超级管理员）：结束原公司任职并建立新公司任职，保留全局人员与 IM 用户 */
    @Transactional
    public RestResult transferCompany(String employeeId, int fromCompanyId, int toCompanyId,
                                      int toDepartmentId, EmployeePojo employmentInfo) throws Exception {
        scopeService.requireSuperAdmin();
        if (isBlank(employeeId) || fromCompanyId <= 0 || toCompanyId <= 0 || toDepartmentId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (!employeeEntityRepository.findById(employeeId).isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        if (organizationTreeCache.companyOf(toDepartmentId) != toCompanyId) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<EmploymentEntity> from = employmentRepository
                .findByEmployeeIdAndCompanyId(employeeId, fromCompanyId);
        if (!from.isPresent()) {
            return RestResult.error(ERROR_EMPLOYMENT_NOT_EXIST);
        }
        long now = System.currentTimeMillis();
        EmploymentEntity fromEmployment = from.get();
        fromEmployment.status = EmploymentEntity.STATUS_LEFT;
        fromEmployment.endDt = now;
        fromEmployment.updateDt = now;
        employmentRepository.save(fromEmployment);
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, fromCompanyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
            dept.status = EmploymentDeptEntity.STATUS_LEFT;
            dept.isPrimary = false;
            dept.updateDt = now;
            employmentDeptRepository.save(dept);
        }
        EmployeePojo info = employmentInfo == null ? new EmployeePojo() : employmentInfo;
        info.employeeId = employeeId;
        upsertEmployment(info, employeeId, toCompanyId, true, now, true);
        upsertEmploymentDept(employeeId, toCompanyId, toDepartmentId, true, info.sort, now);
        SyncResult sync = syncRelationships(employeeId);
        syncGroups(employeeId, sync);
        refreshPrimaryMirror(employeeId);
        systemConfigService.bumpOrgVersion();
        LOG.info("employee {} transferred from company {} to {} / {}", employeeId, fromCompanyId, toCompanyId, toDepartmentId);
        return RestResult.ok(null);
    }

    // ------------------------------------------------------------------ 全局删除（超管）

    @Transactional
    public RestResult deleteGlobal(String employeeId, boolean destroyIMUser) throws Exception {
        if (isBlank(employeeId)) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        scopeService.requireSuperAdmin();
        Optional<EmployeeEntity> optional = employeeEntityRepository.findById(employeeId);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        List<RelationshipEntity> relationships = relationshipEntityRepository.getEmployeeRelationships(employeeId);
        Set<Integer> orgIds = new HashSet<>();
        for (RelationshipEntity relationship : relationships) {
            orgIds.add(relationship.organizationId);
        }
        for (Integer orgId : orgIds) {
            Optional<OrganizationEntity> organization = organizationEntityRepository.findById(orgId);
            if (organization.isPresent() && Objects.equals(organization.get().managerId, employeeId)) {
                return RestResult.error(ERROR_CANNOT_DELETE_ORGANIZATION_MANAGER);
            }
        }
        relationshipEntityRepository.deleteAll(relationships);
        employmentDeptRepository.deleteAll(employmentDeptRepository.findByEmployeeId(employeeId));
        employmentRepository.deleteAll(employmentRepository.findByEmployeeId(employeeId));
        // 注意：Spring Data JPA 的 deleteById 在记录不存在时会抛异常，高管标记可能本来就不存在
        executiveRepository.findById(employeeId).ifPresent(executiveRepository::delete);
        employeeEntityRepository.deleteById(employeeId);
        if (userPasswordRepository != null) {
            try {
                userPasswordRepository.deleteById(employeeId);
            } catch (Exception e) {
                LOG.warn("delete user password failed: {}", e.getMessage());
            }
        }
        for (Integer orgId : orgIds) {
            updateOrganizationMemberCount(orgId);
            Optional<OrganizationEntity> organization = organizationEntityRepository.findById(orgId);
            if (organization.isPresent() && !isBlank(organization.get().groupId)) {
                try {
                    quitGroup(organization.get().groupId, Collections.singletonList(employeeId));
                } catch (Exception e) {
                    LOG.warn("quit group failed: {}", e.getMessage());
                }
            }
        }
        if (destroyIMUser) {
            try {
                destroyImUser(employeeId);
            } catch (Exception e) {
                LOG.error("Failed to destroy IM user, employeeId: {}, error: {}", employeeId, e.getMessage(), e);
            }
        }
        systemConfigService.bumpOrgVersion();
        LOG.info("employee {} globally deleted", employeeId);
        return RestResult.ok(null);
    }

    // ------------------------------------------------------------------ 员工密码

    @Transactional
    public RestResult updatePassword(String employeeId, String password) throws Exception {
        if (isBlank(employeeId) || isBlank(password) || password.length() < 6) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (!employeeEntityRepository.findById(employeeId).isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        scopeService.requireManageEmployee(employeeId);
        User operator = scopeService.currentAdmin();
        boolean superAdmin = operator != null && operator.isSuperAdmin();
        if (!superAdmin) {
            // 只有员工的所有任职都落在当前管理员管理范围内时，才允许修改密码；
            // 有一条超出范围就要求超级管理员处理（避免影响其它公司的账号）。
            ScopeContext scope = scopeService.requireAdminScope();
            List<EmploymentDeptEntity> departments = employmentDeptRepository
                    .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE);
            for (EmploymentDeptEntity department : departments) {
                if (!scope.canManageOrg(department.departmentId)) {
                    return RestResult.result(ERROR_NO_RIGHT.code,
                            "该员工在超出您管理范围的公司/部门任职，密码需由超级管理员修改", null);
                }
            }
            // 只有公司任职、没有部门任职的兜底
            for (Integer companyId : employmentRepository.findActiveCompanyIds(employeeId)) {
                boolean hasManagedDepartment = false;
                for (EmploymentDeptEntity department : departments) {
                    if (department.companyId == companyId && scope.canManageOrg(department.departmentId)) {
                        hasManagedDepartment = true;
                        break;
                    }
                }
                if (!hasManagedDepartment && !scope.canManageCompany(companyId)) {
                    return RestResult.result(ERROR_NO_RIGHT.code,
                            "该员工在超出您管理范围的公司/部门任职，密码需由超级管理员修改", null);
                }
            }
        }
        if (userPasswordRepository == null) {
            LOG.warn("Secondary datasource not configured, cannot update password for user: {}", employeeId);
            return RestResult.error(ERROR_SERVER_ERROR);
        }
        saveUserPassword(employeeId, password);
        return RestResult.ok(null);
    }

    // ------------------------------------------------------------------ 任职与关系同步

    private EmploymentEntity upsertEmployment(EmployeePojo pojo, String employeeId, int companyId,
                                              boolean createIfMissing, long now, boolean overwriteFields) {
        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId(employeeId, companyId).orElse(null);
        if (employment == null) {
            if (!createIfMissing) {
                return null;
            }
            employment = new EmploymentEntity();
            employment.employeeId = employeeId;
            employment.companyId = companyId;
            employment.createDt = now;
            employment.startDt = now;
        }
        if (employment.status != EmploymentEntity.STATUS_ACTIVE) {
            employment.status = EmploymentEntity.STATUS_ACTIVE;
            employment.startDt = now;
            employment.endDt = 0;
        }
        if (overwriteFields && pojo != null) {
            employment.title = pojo.title;
            employment.level = pojo.level;
            employment.jobNumber = pojo.jobNumber;
            employment.joinTime = pojo.joinTime;
            employment.type = pojo.type;
            employment.office = pojo.office;
            employment.ext = pojo.ext;
            employment.city = pojo.city;
        }
        employment.updateDt = now;
        return employmentRepository.save(employment);
    }

    private void ensureEmployment(String employeeId, int companyId, long now) {
        EmploymentEntity employment = employmentRepository
                .findByEmployeeIdAndCompanyId(employeeId, companyId).orElse(null);
        if (employment == null) {
            employment = new EmploymentEntity();
            employment.employeeId = employeeId;
            employment.companyId = companyId;
            employment.status = EmploymentEntity.STATUS_ACTIVE;
            employment.startDt = now;
            employment.createDt = now;
        } else if (employment.status != EmploymentEntity.STATUS_ACTIVE) {
            employment.status = EmploymentEntity.STATUS_ACTIVE;
            employment.startDt = now;
            employment.endDt = 0;
        }
        employment.updateDt = now;
        employmentRepository.save(employment);
    }

    private EmploymentDeptEntity upsertEmploymentDept(String employeeId, int companyId, int departmentId,
                                                      boolean preferPrimary, int sort, long now) {
        EmploymentDeptId id = new EmploymentDeptId(employeeId, departmentId);
        EmploymentDeptEntity entity = employmentDeptRepository.findById(id).orElse(null);
        if (entity == null) {
            entity = new EmploymentDeptEntity();
            entity.employeeId = employeeId;
            entity.departmentId = departmentId;
            entity.createDt = now;
        }
        entity.companyId = companyId;
        entity.status = EmploymentDeptEntity.STATUS_ACTIVE;
        entity.sort = sort;
        entity.updateDt = now;
        if (!hasPrimaryDepartment(employeeId, companyId, departmentId)) {
            entity.isPrimary = true;
        }
        return employmentDeptRepository.save(entity);
    }

    private boolean hasPrimaryDepartment(String employeeId, int companyId, int excludeDepartmentId) {
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
            if (dept.departmentId != excludeDepartmentId && dept.isPrimary) {
                return true;
            }
        }
        return false;
    }

    /** 主部门被移除后，在同一公司内重新选一个（排序最靠前） */
    private void ensurePrimaryDepartment(String employeeId, int companyId, long now) {
        List<EmploymentDeptEntity> depts = employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE);
        if (depts.isEmpty()) {
            return;
        }
        for (EmploymentDeptEntity dept : depts) {
            if (dept.isPrimary) {
                return;
            }
        }
        EmploymentDeptEntity first = depts.get(0);
        first.isPrimary = true;
        first.updateDt = now;
        employmentDeptRepository.save(first);
    }

    /**
     * 按当前有效部门任职重建员工的组织关系（t_relationship）。
     * 重建式同步可以顺带修掉历史遗留的脏关系（同一部门多 depth 等）。
     */
    private SyncResult syncRelationships(String employeeId) {
        List<RelationshipEntity> old = relationshipEntityRepository.getEmployeeRelationships(employeeId);
        Set<Integer> oldOrgIds = new HashSet<>();
        for (RelationshipEntity relationship : old) {
            oldOrgIds.add(relationship.organizationId);
        }
        relationshipEntityRepository.deleteAll(old);

        List<EmploymentDeptEntity> departments = employmentDeptRepository
                .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE);
        Set<Integer> newOrgIds = new LinkedHashSet<>();
        Set<String> inserted = new HashSet<>();
        long now = System.currentTimeMillis();
        for (EmploymentDeptEntity department : departments) {
            List<Integer> chain = new ArrayList<>(organizationTreeCache.ancestors(department.departmentId));
            chain.add(department.departmentId);
            int parentOrgId = 0;
            for (int depth = 0; depth < chain.size(); depth++) {
                int orgId = chain.get(depth);
                newOrgIds.add(orgId);
                boolean bottom = depth == chain.size() - 1;
                String key = orgId + ":" + depth + ":" + bottom;
                if (!inserted.add(key)) {
                    parentOrgId = orgId;
                    continue;
                }
                RelationshipEntity relationship = new RelationshipEntity();
                relationship.employeeId = employeeId;
                relationship.organizationId = orgId;
                relationship.depth = depth;
                relationship.parentOrganizationId = parentOrgId;
                relationship.bottom = bottom;
                relationship.createDt = now;
                relationship.updateDt = now;
                try {
                    relationshipEntityRepository.save(relationship);
                } catch (Exception e) {
                    LOG.debug("duplicate relationship skipped: {}", key);
                }
                parentOrgId = orgId;
            }
        }
        Set<Integer> union = new HashSet<>(oldOrgIds);
        union.addAll(newOrgIds);
        for (Integer orgId : union) {
            updateOrganizationMemberCount(orgId);
        }
        return new SyncResult(oldOrgIds, newOrgIds);
    }

    private void syncGroups(String employeeId, SyncResult sync) {
        for (Integer orgId : sync.oldOrgIds) {
            if (sync.newOrgIds.contains(orgId)) {
                continue;
            }
            OrganizationEntity organization = organizationTreeCache.node(orgId);
            if (organization != null && !isBlank(organization.groupId)) {
                try {
                    quitGroup(organization.groupId, Collections.singletonList(employeeId));
                } catch (Exception e) {
                    LOG.warn("sync group quit failed, org {}: {}", orgId, e.getMessage());
                }
            }
        }
        for (Integer orgId : sync.newOrgIds) {
            if (sync.oldOrgIds.contains(orgId)) {
                continue;
            }
            OrganizationEntity organization = organizationTreeCache.node(orgId);
            if (organization != null && !isBlank(organization.groupId)) {
                try {
                    addGroup(organization.groupId, organization.managerId, Collections.singletonList(employeeId));
                } catch (Exception e) {
                    LOG.warn("sync group join failed, org {}: {}", orgId, e.getMessage());
                }
            }
        }
    }

    /** 把 t_employee.organization_id / sort 维护为主部门镜像，兼容旧查询与前端排序 */
    private void refreshPrimaryMirror(String employeeId) {
        Optional<EmployeeEntity> optional = employeeEntityRepository.findById(employeeId);
        if (!optional.isPresent()) {
            return;
        }
        EmployeeEntity entity = optional.get();
        int displayDepartment = 0;
        int displaySort = entity.sort;
        List<EmploymentEntity> employments = employmentRepository
                .findByEmployeeIdAndStatus(employeeId, EmploymentEntity.STATUS_ACTIVE);
        for (EmploymentEntity employment : employments) {
            List<EmploymentDeptEntity> depts = employmentDeptRepository
                    .findByEmployeeIdAndCompanyIdAndStatus(employeeId, employment.companyId, EmploymentDeptEntity.STATUS_ACTIVE);
            if (depts.isEmpty()) {
                continue;
            }
            EmploymentDeptEntity display = depts.get(0);
            for (EmploymentDeptEntity dept : depts) {
                if (dept.isPrimary) {
                    display = dept;
                    break;
                }
            }
            displayDepartment = display.departmentId;
            displaySort = display.sort;
            break;
        }
        entity.organizationId = displayDepartment;
        entity.sort = displaySort;
        entity.updateDt = System.currentTimeMillis();
        employeeEntityRepository.save(entity);
    }

    private void updateOrganizationMemberCount(int organizationId) {
        organizationEntityRepository.updateOrganizationMemberCount(organizationId);
    }

    // ------------------------------------------------------------------ IM

    private String createOrUpdateImUser(EmployeePojo pojo) throws Exception {
        InputOutputUserInfo inputOutputUserInfo = new InputOutputUserInfo();
        inputOutputUserInfo.setUserId(pojo.employeeId);
        inputOutputUserInfo.setDisplayName(pojo.name);
        inputOutputUserInfo.setGender(pojo.gender);
        inputOutputUserInfo.setPortrait(pojo.portraitUrl);
        if (syncUserMobile) {
            inputOutputUserInfo.setMobile(pojo.mobile);
        }
        inputOutputUserInfo.setEmail(pojo.email);

        try {
            boolean needCreateUserInImServer;
            if (!isBlank(pojo.employeeId)) {
                IMResult<InputOutputUserInfo> exists = retryImCall(
                        () -> UserAdmin.getUserByUserId(pojo.employeeId), "getUserByUserId");
                if (exists.getErrorCode() == ErrorCode.ERROR_CODE_SUCCESS) {
                    needCreateUserInImServer = false;
                    inputOutputUserInfo.setName(exists.getResult().getName());
                } else if (exists.getErrorCode() == ErrorCode.ERROR_CODE_NOT_EXIST) {
                    if (syncUserMobile && !isBlank(pojo.mobile)) {
                        IMResult<InputOutputUserInfo> mobileUser = retryImCall(
                                () -> UserAdmin.getUserByMobile(pojo.mobile), "getUserByMobile");
                        if (mobileUser.getErrorCode() == ErrorCode.ERROR_CODE_SUCCESS) {
                            throw new IllegalStateException("用户ID不存在，但手机号已被其他用户使用");
                        } else if (mobileUser.getErrorCode() != ErrorCode.ERROR_CODE_NOT_EXIST) {
                            throw new IMServerException();
                        }
                    }
                    needCreateUserInImServer = true;
                } else {
                    throw new IMServerException();
                }
            } else {
                if (syncUserMobile && !isBlank(pojo.mobile)) {
                    IMResult<InputOutputUserInfo> byMobile = retryImCall(
                            () -> UserAdmin.getUserByMobile(pojo.mobile), "getUserByMobile");
                    if (byMobile.getErrorCode() == ErrorCode.ERROR_CODE_SUCCESS) {
                        pojo.employeeId = byMobile.getResult().getUserId();
                        inputOutputUserInfo.setName(byMobile.getResult().getName());
                        inputOutputUserInfo.setUserId(pojo.employeeId);
                        needCreateUserInImServer = false;
                    } else if (byMobile.getErrorCode() == ErrorCode.ERROR_CODE_NOT_EXIST) {
                        needCreateUserInImServer = true;
                    } else {
                        throw new IMServerException();
                    }
                } else {
                    needCreateUserInImServer = true;
                }
            }

            if (needCreateUserInImServer) {
                inputOutputUserInfo.setName(UUID.randomUUID().toString());
                IMResult<OutputCreateUser> created = retryImCall(
                        () -> UserAdmin.createUser(inputOutputUserInfo), "createUser");
                if (created.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                    throw new IMServerException();
                }
                pojo.employeeId = created.getResult().getUserId();
            } else {
                int mask = ProtoConstants.UpdateUserInfoMask.Update_User_DisplayName
                        | ProtoConstants.UpdateUserInfoMask.Update_User_Gender
                        | ProtoConstants.UpdateUserInfoMask.Update_User_Portrait
                        | ProtoConstants.UpdateUserInfoMask.Update_User_Email;
                if (syncUserMobile) {
                    mask |= ProtoConstants.UpdateUserInfoMask.Update_User_Mobile;
                }
                final int updateMask = mask;
                IMResult<Void> updated = retryImCall(
                        () -> UserAdmin.updateUserInfo(inputOutputUserInfo, updateMask), "updateUserInfo");
                if (updated.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                    throw new IMServerException();
                }
            }
            return pojo.employeeId;
        } catch (Exception e) {
            LOG.error("create/update IM user failed: {}", e.getMessage(), e);
            throw new IMServerException();
        }
    }

    private void updateImUser(EmployeePojo pojo) throws IMServerException {
        try {
            IMResult<InputOutputUserInfo> current = UserAdmin.getUserByUserId(pojo.employeeId);
            if (current.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                throw new IMServerException();
            }
            InputOutputUserInfo info = new InputOutputUserInfo();
            info.setUserId(pojo.employeeId);
            int mask = 0;
            if (!isEqual(pojo.name, current.getResult().getDisplayName())) {
                info.setDisplayName(pojo.name);
                mask |= ProtoConstants.UpdateUserInfoMask.Update_User_DisplayName;
            }
            if (syncUserMobile && !isEqual(pojo.mobile, current.getResult().getMobile())) {
                info.setMobile(pojo.mobile);
                mask |= ProtoConstants.UpdateUserInfoMask.Update_User_Mobile;
            }
            if (!isEqual(pojo.portraitUrl, current.getResult().getPortrait())) {
                info.setPortrait(pojo.portraitUrl);
                mask |= ProtoConstants.UpdateUserInfoMask.Update_User_Portrait;
            }
            if (pojo.gender != current.getResult().getGender()) {
                info.setGender(pojo.gender);
                mask |= ProtoConstants.UpdateUserInfoMask.Update_User_Gender;
            }
            if (!isEqual(pojo.email, current.getResult().getEmail())) {
                info.setEmail(pojo.email);
                mask |= ProtoConstants.UpdateUserInfoMask.Update_User_Email;
            }
            if (mask != 0) {
                IMResult<Void> result = UserAdmin.updateUserInfo(info, mask);
                if (result.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                    throw new IMServerException();
                }
            }
        } catch (Exception e) {
            LOG.error("update IM user failed: {}", e.getMessage(), e);
            throw new IMServerException();
        }
    }

    private void destroyImUser(String employeeId) throws Exception {
        IMResult<Void> result = UserAdmin.destroyUser(employeeId);
        if (result != null && result.getErrorCode() == ErrorCode.ERROR_CODE_SUCCESS) {
            LOG.info("IM user destroyed: {}", employeeId);
            return;
        }
        LOG.warn("destroy IM user {} returned {}", employeeId, result == null ? "null" : result.getErrorCode());
    }

    private void saveUserPassword(String userId, String password) throws Exception {
        if (userPasswordRepository == null) {
            LOG.warn("Secondary datasource not configured, skip saving password for user: {}", userId);
            return;
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        digest.reset();
        String salt = UUID.randomUUID().toString();
        digest.update(salt.getBytes(StandardCharsets.UTF_8));
        byte[] hashed = digest.digest(password.getBytes(StandardCharsets.UTF_8));
        String hashedPwd = Base64.getEncoder().encodeToString(hashed);
        userPasswordRepository.save(new UserPassword(userId, hashedPwd, salt));
    }

    private void quitGroup(String groupId, Collection<String> members) throws IMServerException {
        if (isBlank(groupId) || members == null || members.isEmpty()) {
            return;
        }
        try {
            GroupAdmin.kickoffGroupMembers(mAdminId, groupId, new ArrayList<>(members), null, null);
        } catch (Exception e) {
            LOG.error("Quit group failed, groupId: {}, error: {}", groupId, e.getMessage(), e);
            throw new IMServerException();
        }
    }

    private void addGroup(String groupId, String owner, Collection<String> members) throws IMServerException {
        if (isBlank(groupId) || members == null || members.isEmpty()) {
            return;
        }
        List<PojoGroupMember> pojoGroupMembers = new ArrayList<>();
        for (String member : members) {
            if (isBlank(member)) {
                continue;
            }
            PojoGroupMember pojoGroupMember = new PojoGroupMember();
            pojoGroupMember.setMember_id(member);
            if (member.equals(owner)) {
                pojoGroupMember.setType(ProtoConstants.GroupMemberType.GroupMemberType_Owner);
            }
            pojoGroupMembers.add(pojoGroupMember);
        }
        if (pojoGroupMembers.isEmpty()) {
            return;
        }
        try {
            GroupAdmin.addGroupMembers(mAdminId, groupId, pojoGroupMembers, null, null);
        } catch (Exception e) {
            LOG.error("Add group members failed, groupId: {}, error: {}", groupId, e.getMessage(), e);
            throw new IMServerException();
        }
    }

    private <T> IMResult<T> retryImCall(ImCall<T> call, String description) throws Exception {
        int maxRetries = 5;
        long sleepMs = 500;
        for (int i = 0; i < maxRetries; i++) {
            IMResult<T> result = call.execute();
            if (result.getErrorCode() == ErrorCode.ERROR_CODE_OVER_FREQUENCY) {
                if (i < maxRetries - 1) {
                    LOG.warn("IM call over frequency, retry {}/{} after {}ms: {}", i + 1, maxRetries, sleepMs, description);
                    Thread.sleep(sleepMs);
                    if (sleepMs < 3000) {
                        sleepMs *= 2;
                    }
                    continue;
                }
            }
            return result;
        }
        return null;
    }

    @FunctionalInterface
    private interface ImCall<T> {
        IMResult<T> execute() throws Exception;
    }

    private int resolveCompanyId(EmployeePojo pojo, EmployeeEntity entity) {
        if (pojo.companyId > 0) {
            return pojo.companyId;
        }
        if (pojo.organizationId > 0) {
            int companyId = organizationTreeCache.companyOf(pojo.organizationId);
            if (companyId > 0) {
                return companyId;
            }
        }
        List<Integer> companies = employmentRepository.findActiveCompanyIds(entity.employeeId);
        return companies.isEmpty() ? 0 : companies.get(0);
    }

    /** 调用方是否明确带入了公司内任职字段（用于“关联已有人员”时避免误清空任职信息） */
    private static boolean hasEmploymentInfo(EmployeePojo pojo) {
        return pojo.title != null || pojo.level != 0 || pojo.jobNumber != null
                || pojo.joinTime != null || pojo.office != null || pojo.ext != null
                || pojo.city != null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static boolean isEqual(String left, String right) {
        if (isBlank(left)) {
            return isBlank(right);
        }
        return left.equals(right);
    }

    private static class SyncResult {
        private final Set<Integer> oldOrgIds;
        private final Set<Integer> newOrgIds;

        SyncResult(Set<Integer> oldOrgIds, Set<Integer> newOrgIds) {
            this.oldOrgIds = oldOrgIds;
            this.newOrgIds = newOrgIds;
        }
    }
}
