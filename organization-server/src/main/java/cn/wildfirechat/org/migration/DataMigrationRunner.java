package cn.wildfirechat.org.migration;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.PostConstruct;
import java.util.*;

/**
 * 数据迁移执行器：替代 Flyway。
 *
 * <p>本项目同时支持 MySQL / H2 / 达梦，SQL 方言差异较大，Flyway 的 SQL 迁移脚本难以通用；
 * 而 {@code ddl-auto=update} 已经负责建表/加列，因此这里只做**数据回填**，
 * 用 Java 实现幂等迁移，版本记录在 {@code t_schema_version}。
 *
 * <p>迁移失败会阻止服务启动（避免半迁移状态对外提供服务）。
 */
@Component
@Order(0)
public class DataMigrationRunner implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(DataMigrationRunner.class);

    /** 当前最新迁移版本 */
    public static final int LATEST_VERSION = 3;

    @Autowired
    private SchemaVersionRepository schemaVersionRepository;
    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private SystemConfigRepository systemConfigRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;
    @Autowired
    private PlatformTransactionManager primaryTransactionManager;

    private TransactionTemplate transactionTemplate;

    @PostConstruct
    private void init() {
        transactionTemplate = new TransactionTemplate(primaryTransactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<Integer> applied = new HashSet<>();
        schemaVersionRepository.findAll().forEach(entity -> applied.add(entity.version));

        for (int version = 1; version <= LATEST_VERSION; version++) {
            if (applied.contains(version)) {
                continue;
            }
            final int v = version;
            transactionTemplate.executeWithoutResult(status -> {
                LOG.info("Running data migration V{} ...", v);
                switch (v) {
                    case 1:
                        migrateOrganizations();
                        break;
                    case 2:
                        migrateRolesAndConfig();
                        break;
                    case 3:
                        migrateEmployments();
                        break;
                    default:
                        break;
                }
                schemaVersionRepository.save(new SchemaVersionEntity(v, System.currentTimeMillis()));
            });
            LOG.info("Data migration V{} done", version);
        }

        // 幂等的默认配置补齐：即使版本已是最新，也确保配置项存在（例如老库升级后第一次启动）
        ensureDefaultConfig();
        organizationTreeCache.invalidate();
        checkDataQuality();
    }

    /**
     * V1：回填组织表的公司归属与类型。
     * 根节点（parentId=0）就是公司，companyId=自身；部门 companyId=所在公司根节点 ID。
     */
    private void migrateOrganizations() {
        List<OrganizationEntity> organizations = organizationEntityRepository.findAll();
        if (organizations.isEmpty()) {
            return;
        }
        Map<Integer, OrganizationEntity> map = new HashMap<>();
        for (OrganizationEntity entity : organizations) {
            map.put(entity.id, entity);
        }
        long now = System.currentTimeMillis();
        for (OrganizationEntity entity : organizations) {
            int rootId = entity.id;
            int guard = 0;
            OrganizationEntity current = entity;
            while (current.parentId > 0) {
                OrganizationEntity parent = map.get(current.parentId);
                if (parent == null || ++guard > 1000) {
                    LOG.warn("Organization {} has broken parent chain, keep company_id unchanged", entity.id);
                    rootId = entity.companyId > 0 ? entity.companyId : entity.id;
                    break;
                }
                current = parent;
                rootId = parent.id;
            }
            if (entity.parentId == 0) {
                entity.orgType = OrganizationEntity.TYPE_COMPANY;
                entity.companyId = entity.id;
            } else {
                entity.orgType = OrganizationEntity.TYPE_DEPARTMENT;
                entity.companyId = rootId;
            }
            entity.updateDt = now;
            organizationEntityRepository.save(entity);
        }
        LOG.info("V1 migrated company attribution for {} organizations", organizations.size());
    }

    /**
     * V2：角色映射（兼容旧库）与默认配置。
     * 旧 admin -> super_admin，旧 user -> viewer（只读管理员），其他未知角色 -> viewer（最小权限）。
     */
    private void migrateRolesAndConfig() {
        // 旧版本的 admin 实际是“全局管理员”，升级后必须变成超级管理员；
        // 新版本的普通管理员角色同样叫 admin，这里依赖迁移只执行一次（t_schema_version）避免误伤。
        for (User user : userRepository.findAll()) {
            String role = user.getRole();
            if (User.ROLE_SUPER_ADMIN.equals(role) || User.ROLE_VIEWER.equals(role)) {
                continue;
            }
            if ("admin".equals(role) || User.ROLE_ADMIN.equals(role)) {
                user.setRole(User.ROLE_SUPER_ADMIN);
            } else {
                user.setRole(User.ROLE_VIEWER);
            }
            userRepository.save(user);
            LOG.info("V2 role migrated: account={}, {} -> {}", user.getAccount(), role, user.getRole());
        }
        ensureDefaultConfig();
    }

    private void ensureDefaultConfig() {
        long now = System.currentTimeMillis();
        if (!systemConfigRepository.findById(SystemConfigEntity.KEY_CLIENT_VISIBILITY).isPresent()) {
            systemConfigRepository.save(new SystemConfigEntity(
                    SystemConfigEntity.KEY_CLIENT_VISIBILITY, SystemConfigEntity.VISIBILITY_ALL, now));
        }
        if (!systemConfigRepository.findById(SystemConfigEntity.KEY_CLIENT_ORG_VERSION).isPresent()) {
            systemConfigRepository.save(new SystemConfigEntity(
                    SystemConfigEntity.KEY_CLIENT_ORG_VERSION, "1", now));
        }
    }

    /**
     * V3：由现有 bottom=true 关系 + t_employee 旧列回填雇佣关系与部门任职。
     * 主部门优先取 t_employee.organization_id，否则取该员工在该公司下排序最靠前的部门。
     */
    private void migrateEmployments() {
        List<EmployeeEntity> employees = new ArrayList<>();
        employeeEntityRepository.findAll().forEach(employees::add);
        if (employees.isEmpty()) {
            return;
        }
        Map<Integer, OrganizationEntity> organizations = new HashMap<>();
        for (OrganizationEntity entity : organizationEntityRepository.findAll()) {
            organizations.put(entity.id, entity);
        }
        Map<String, List<RelationshipEntity>> bottomByEmployee = new HashMap<>();
        for (RelationshipEntity relationship : relationshipEntityRepository.findAllBottomRelationships()) {
            bottomByEmployee.computeIfAbsent(relationship.employeeId, k -> new ArrayList<>()).add(relationship);
        }

        long now = System.currentTimeMillis();
        int createdEmployments = 0;
        int createdDepartments = 0;
        for (EmployeeEntity employee : employees) {
            List<RelationshipEntity> bottoms = bottomByEmployee.get(employee.employeeId);
            if (bottoms == null || bottoms.isEmpty()) {
                if (employee.organizationId <= 0) {
                    continue;
                }
                RelationshipEntity synthetic = new RelationshipEntity();
                synthetic.employeeId = employee.employeeId;
                synthetic.organizationId = employee.organizationId;
                synthetic.bottom = true;
                bottoms = Collections.singletonList(synthetic);
            }
            // 按公司分组
            Map<Integer, List<RelationshipEntity>> byCompany = new LinkedHashMap<>();
            for (RelationshipEntity relationship : bottoms) {
                OrganizationEntity organization = organizations.get(relationship.organizationId);
                if (organization == null) {
                    continue;
                }
                int companyId = organization.companyId > 0 ? organization.companyId : findCompanyId(organization, organizations);
                byCompany.computeIfAbsent(companyId, k -> new ArrayList<>()).add(relationship);
            }
            for (Map.Entry<Integer, List<RelationshipEntity>> entry : byCompany.entrySet()) {
                int companyId = entry.getKey();
                if (companyId <= 0) {
                    continue;
                }
                if (!employmentRepository.findByEmployeeIdAndCompanyId(employee.employeeId, companyId).isPresent()) {
                    EmploymentEntity employment = new EmploymentEntity();
                    employment.employeeId = employee.employeeId;
                    employment.companyId = companyId;
                    employment.title = employee.title;
                    employment.level = employee.level;
                    employment.jobNumber = employee.jobNumber;
                    employment.joinTime = employee.joinTime;
                    employment.type = employee.type;
                    employment.office = employee.office;
                    employment.ext = employee.ext;
                    employment.city = employee.city;
                    employment.status = EmploymentEntity.STATUS_ACTIVE;
                    employment.startDt = employee.createDt > 0 ? employee.createDt : now;
                    employment.createDt = employee.createDt > 0 ? employee.createDt : now;
                    employment.updateDt = employee.updateDt > 0 ? employee.updateDt : now;
                    employmentRepository.save(employment);
                    createdEmployments++;
                }
                // 部门任职
                List<RelationshipEntity> departments = new ArrayList<>(entry.getValue());
                departments.sort(Comparator.comparingInt(r -> {
                    OrganizationEntity organization = organizations.get(r.organizationId);
                    return organization == null ? Integer.MAX_VALUE : organization.sort;
                }));
                boolean primaryAssigned = false;
                // 已存在的主部门优先保留
                for (EmploymentDeptEntity existing : employmentDeptRepository
                        .findByEmployeeIdAndCompanyIdAndStatus(employee.employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)) {
                    if (existing.isPrimary) {
                        primaryAssigned = true;
                        break;
                    }
                }
                for (RelationshipEntity department : departments) {
                    EmploymentDeptId id = new EmploymentDeptId(employee.employeeId, department.organizationId);
                    if (employmentDeptRepository.findById(id).isPresent()) {
                        continue;
                    }
                    EmploymentDeptEntity entity = new EmploymentDeptEntity();
                    entity.employeeId = employee.employeeId;
                    entity.departmentId = department.organizationId;
                    entity.companyId = companyId;
                    boolean primary = !primaryAssigned && employee.organizationId == department.organizationId;
                    if (!primaryAssigned && employee.organizationId != department.organizationId
                            && department == departments.get(0)) {
                        // 旧 organization_id 不在现有关系里时，用排序最前的部门兜底
                        primary = true;
                    }
                    entity.isPrimary = primary;
                    if (primary) {
                        primaryAssigned = true;
                    }
                    entity.sort = employee.sort;
                    entity.status = EmploymentDeptEntity.STATUS_ACTIVE;
                    entity.createDt = now;
                    entity.updateDt = now;
                    employmentDeptRepository.save(entity);
                    createdDepartments++;
                }
            }
        }
        LOG.info("V3 migrated employments: {}, department assignments: {}", createdEmployments, createdDepartments);
    }

    private int findCompanyId(OrganizationEntity organization, Map<Integer, OrganizationEntity> organizations) {
        OrganizationEntity current = organization;
        int guard = 0;
        while (current.parentId > 0) {
            OrganizationEntity parent = organizations.get(current.parentId);
            if (parent == null || ++guard > 1000) {
                return 0;
            }
            current = parent;
        }
        return current.id;
    }

    /** 数据质量检查：只告警不阻塞（唯一约束等需要运维确认后再补） */
    private void checkDataQuality() {
        try {
            List<String> duplicates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (EmployeeEntity employee : employeeEntityRepository.findAll()) {
                if (employee.mobile != null && !employee.mobile.isEmpty() && !seen.add("m:" + employee.mobile)) {
                    duplicates.add("mobile=" + employee.mobile);
                }
                if (employee.email != null && !employee.email.isEmpty() && !seen.add("e:" + employee.email)) {
                    duplicates.add("email=" + employee.email);
                }
            }
            if (!duplicates.isEmpty()) {
                LOG.warn("检测到 t_employee 重复的手机号/邮箱，建议清理后再补唯一约束: {}", duplicates);
            }
        } catch (Exception e) {
            LOG.warn("Data quality check failed: {}", e.getMessage());
        }
    }
}
