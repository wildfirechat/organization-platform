package cn.wildfirechat.org.importer;

import cn.wildfirechat.org.RestResult;
import cn.wildfirechat.org.config.SystemConfigService;
import cn.wildfirechat.org.employee.EmployeeDomainService;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.CreateEmployeeResult;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 导入执行阶段：预检全部通过后，按计划创建组织、人员与任职关系。
 *
 * <p>本地数据库操作尽量连续完成；IM 用户创建由 {@link EmployeeDomainService} 内部处理，
 * 失败的行会记录到任务失败明细，不阻断整批（外部副作用无法回滚，失败可重试）。
 */
@Component
public class ImportExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(ImportExecutor.class);

    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private EmployeeDomainService employeeDomainService;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;
    @Autowired
    private SystemConfigService systemConfigService;

    public void execute(PrecheckResult plan, cn.wildfirechat.org.pojo.ImportJob job, ScopeContext scope) {
        Map<String, Integer> organizationIdByPath = new HashMap<>();
        createOrganizations(plan, organizationIdByPath);
        organizationTreeCache.invalidate();

        // 首次导入时新建的部门不在导入开始前计算的 ScopeContext 里，不补进去会整批报
        // “manage organization denied: <新部门ID>”（第二次导入因为部门已存在才成功）。
        if (!scope.isPlatformAdmin()) {
            Set<Integer> createdOrgIds = new HashSet<>();
            for (PrecheckResult.OrgPlan orgPlan : plan.organizations.values()) {
                if (orgPlan.existingId <= 0 && orgPlan.createdId > 0) {
                    createdOrgIds.add(orgPlan.createdId);
                }
            }
            if (!createdOrgIds.isEmpty()) {
                ScopeContext extendedScope = scope.withAdditionalManagedOrgs(createdOrgIds);
                ScopeService.setThreadScope(extendedScope);
                LOG.info("import scope extended with {} newly created organizations", createdOrgIds.size());
            }
        }

        job.setDepartmentCount(plan.organizations.size());
        job.setTotal(plan.rows.size());

        int success = 0;
        int fail = 0;
        for (ImportRow row : plan.rows) {
            try {
                executeRow(row, organizationIdByPath);
                row.executeError = null;
                success++;
            } catch (Exception e) {
                fail++;
                row.executeError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                job.addFailDetail("第" + row.rowNo + "行 " + safe(row.name) + "（" + safe(row.mobile) + "）：" + row.executeError);
                LOG.warn("import row {} failed: {}", row.rowNo, row.executeError);
            }
            job.updateProgress(success + fail, success, fail);
        }

        applyManagers(plan, organizationIdByPath);
        updateMemberCounts(organizationIdByPath);
        systemConfigService.bumpOrgVersion();
        job.setSuccessCount(success);
        job.setFailCount(fail);
        job.updateProgress(success + fail, success, fail);
        LOG.info("import executed: total={}, success={}, fail={}", plan.rows.size(), success, fail);
    }

    private void createOrganizations(PrecheckResult plan, Map<String, Integer> organizationIdByPath) {
        for (PrecheckResult.OrgPlan orgPlan : plan.organizations.values()) {
            if (orgPlan.existingId > 0) {
                organizationIdByPath.put(orgPlan.path, orgPlan.existingId);
            }
        }
        List<PrecheckResult.OrgPlan> plans = new ArrayList<>(plan.organizations.values());
        plans.sort(Comparator.comparingInt(p -> p.depth));
        long now = System.currentTimeMillis();
        for (PrecheckResult.OrgPlan orgPlan : plans) {
            if (orgPlan.existingId > 0) {
                continue;
            }
            int parentId = orgPlan.parentPath == null ? 0 : organizationIdByPath.getOrDefault(orgPlan.parentPath, 0);
            if (orgPlan.parentPath != null && parentId == 0) {
                throw new IllegalStateException("导入组织计划缺少父节点：" + orgPlan.parentPath);
            }
            OrganizationEntity entity = new OrganizationEntity();
            entity.name = orgPlan.name;
            entity.parentId = parentId;
            entity.status = OrganizationEntity.STATUS_NORMAL;
            entity.orgType = parentId == 0 ? OrganizationEntity.TYPE_COMPANY : OrganizationEntity.TYPE_DEPARTMENT;
            entity.sort = 0;
            entity.createDt = now;
            entity.updateDt = now;
            if (parentId == 0) {
                entity.companyId = 0;
                organizationEntityRepository.save(entity);
                entity.companyId = entity.id;
                organizationEntityRepository.save(entity);
            } else {
                String firstSegment = orgPlan.path.contains("/")
                        ? orgPlan.path.substring(0, orgPlan.path.indexOf('/')) : orgPlan.path;
                entity.companyId = organizationIdByPath.getOrDefault(firstSegment, 0);
                organizationEntityRepository.save(entity);
            }
            orgPlan.createdId = entity.id;
            organizationIdByPath.put(orgPlan.path, entity.id);
        }
    }

    private void executeRow(ImportRow row, Map<String, Integer> organizationIdByPath) throws Exception {
        if (row.leafPaths.isEmpty()) {
            throw new IllegalStateException("没有可导入的部门路径");
        }
        String employeeId = row.existingEmployeeId;
        for (String path : row.leafPaths) {
            Integer organizationId = organizationIdByPath.get(path);
            if (organizationId == null || organizationId <= 0) {
                throw new IllegalStateException("部门不存在或未创建成功：" + path);
            }
            EmployeePojo pojo = new EmployeePojo();
            pojo.employeeId = employeeId == null ? (row.userId == null || row.userId.isEmpty() ? null : row.userId) : employeeId;
            pojo.organizationId = organizationId;
            pojo.name = row.name;
            pojo.mobile = row.mobile;
            pojo.email = row.email;
            pojo.title = row.title;
            pojo.level = parseLevel(row.level);
            pojo.jobNumber = row.jobNumber;
            pojo.joinTime = row.joinTime;
            pojo.type = parseType(row.type);
            pojo.gender = parseGender(row.gender);
            pojo.office = row.office;
            pojo.ext = row.ext;
            pojo.city = row.city;
            if (employeeId == null) {
                pojo.password = row.password;
            }
            RestResult result = employeeDomainService.create(pojo);
            if (result.getCode() != RestResult.RestCode.SUCCESS.code) {
                throw new IllegalStateException(result.getMessage());
            }
            Object payload = result.getResult();
            if (payload instanceof CreateEmployeeResult) {
                employeeId = ((CreateEmployeeResult) payload).employeeId;
            } else if (employeeId == null) {
                throw new IllegalStateException("创建员工未返回用户ID");
            }
            row.resolvedEmployeeId = employeeId;
        }
    }

    private void applyManagers(PrecheckResult plan, Map<String, Integer> organizationIdByPath) {
        for (Map.Entry<String, Integer> entry : plan.managerByPath.entrySet()) {
            String path = entry.getKey();
            Integer organizationId = organizationIdByPath.get(path);
            if (organizationId == null || organizationId <= 0) {
                continue;
            }
            ImportRow managerRow = null;
            for (ImportRow row : plan.rows) {
                if (row.rowNo == entry.getValue()) {
                    managerRow = row;
                    break;
                }
            }
            if (managerRow == null || managerRow.resolvedEmployeeId == null) {
                LOG.warn("import manager skipped, row {} did not import successfully: {}", entry.getValue(), path);
                continue;
            }
            boolean belongs = false;
            for (EmploymentDeptEntity dept : employmentDeptRepository.findByEmployeeIdAndStatus(
                    managerRow.resolvedEmployeeId, EmploymentDeptEntity.STATUS_ACTIVE)) {
                if (dept.departmentId == organizationId) {
                    belongs = true;
                    break;
                }
            }
            if (!belongs) {
                LOG.warn("import manager skipped, employee {} not in department {}", managerRow.resolvedEmployeeId, path);
                continue;
            }
            Optional<OrganizationEntity> organization = organizationEntityRepository.findById(organizationId);
            if (!organization.isPresent()) {
                continue;
            }
            OrganizationEntity entity = organization.get();
            entity.managerId = managerRow.resolvedEmployeeId;
            entity.updateDt = System.currentTimeMillis();
            organizationEntityRepository.save(entity);
        }
    }

    private void updateMemberCounts(Map<String, Integer> organizationIdByPath) {
        Set<Integer> ids = new HashSet<>(organizationIdByPath.values());
        for (Integer id : ids) {
            if (id != null && id > 0) {
                organizationEntityRepository.updateOrganizationMemberCount(id);
            }
        }
    }

    private static int parseLevel(String level) {
        if (level == null || level.trim().isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(level.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseType(String type) {
        return "正式".equals(type) || type == null || type.trim().isEmpty() ? 0 : 1;
    }

    private static int parseGender(String gender) {
        if ("男".equals(gender)) {
            return 1;
        }
        if ("女".equals(gender)) {
            return 2;
        }
        return 0;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
