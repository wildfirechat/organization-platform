package cn.wildfirechat.org.assembler;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.pojo.EmployeePojo;
import cn.wildfirechat.org.scope.ReadScope;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 员工视图组装：全局资料来自 t_employee，公司内任职字段来自 t_employment / t_employment_dept。
 *
 * <p>同一员工可能有多家公司任职，展示哪一家取决于：
 * <ol>
 *   <li>调用方指定的公司（后台切换公司/指定部门时）；</li>
 *   <li>否则取“当前读范围能读到”的第一家公司的任职；</li>
 *   <li>再否则取任一有效任职（保证已归档员工也能看到全局资料）。</li>
 * </ol>
 * 绝不返回读范围之外公司的职位/工号等任职信息。
 *
 * <p>“是否高管”也按公司维度：以最终展示的任职公司为准，而不是全局高管标记。
 */
@Component
public class EmployeeViewAssembler {

    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private ExecutiveRepository executiveRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;

    public List<EmployeePojo> assemble(List<EmployeeEntity> employees, ReadScope scope, Integer preferredCompanyId) {
        if (employees == null || employees.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> ids = new ArrayList<>();
        for (EmployeeEntity employee : employees) {
            ids.add(employee.employeeId);
        }
        Map<String, List<EmploymentEntity>> employments = groupEmployments(
                employmentRepository.findByEmployeeIdInAndStatus(ids, EmploymentEntity.STATUS_ACTIVE));
        Map<String, List<EmploymentDeptEntity>> departments = new HashMap<>();
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdInAndStatus(ids, EmploymentDeptEntity.STATUS_ACTIVE)) {
            departments.computeIfAbsent(dept.employeeId, k -> new ArrayList<>()).add(dept);
        }

        Set<Integer> companyIds = new HashSet<>();
        if (preferredCompanyId != null && preferredCompanyId > 0) {
            companyIds.add(preferredCompanyId);
        }
        for (List<EmploymentEntity> list : employments.values()) {
            for (EmploymentEntity employment : list) {
                companyIds.add(employment.companyId);
            }
        }
        Map<Integer, Set<String>> executiveIdsByCompany = executiveIdsByCompany(companyIds);

        List<EmployeePojo> result = new ArrayList<>(employees.size());
        for (EmployeeEntity employee : employees) {
            result.add(assemble(employee,
                    employments.getOrDefault(employee.employeeId, Collections.emptyList()),
                    departments.getOrDefault(employee.employeeId, Collections.emptyList()),
                    scope, preferredCompanyId, executiveIdsByCompany));
        }
        return result;
    }

    public EmployeePojo assemble(EmployeeEntity employee, ReadScope scope, Integer preferredCompanyId) {
        List<EmploymentEntity> employments = employmentRepository
                .findByEmployeeIdAndStatus(employee.employeeId, EmploymentEntity.STATUS_ACTIVE);
        List<EmploymentDeptEntity> departments = employmentDeptRepository
                .findByEmployeeIdAndStatus(employee.employeeId, EmploymentDeptEntity.STATUS_ACTIVE);
        Set<Integer> companyIds = new HashSet<>();
        if (preferredCompanyId != null && preferredCompanyId > 0) {
            companyIds.add(preferredCompanyId);
        }
        for (EmploymentEntity employment : employments) {
            companyIds.add(employment.companyId);
        }
        return assemble(employee, employments, departments, scope, preferredCompanyId,
                executiveIdsByCompany(companyIds));
    }

    private Map<Integer, Set<String>> executiveIdsByCompany(Collection<Integer> companyIds) {
        if (companyIds == null || companyIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, Set<String>> result = new HashMap<>();
        for (ExecutiveEntity executive : executiveRepository.findByCompanyIdIn(companyIds)) {
            result.computeIfAbsent(executive.companyId, k -> new HashSet<>()).add(executive.employeeId);
        }
        return result;
    }

    private EmployeePojo assemble(EmployeeEntity employee,
                                  List<EmploymentEntity> employments,
                                  List<EmploymentDeptEntity> departments,
                                  ReadScope scope,
                                  Integer preferredCompanyId,
                                  Map<Integer, Set<String>> executiveIdsByCompany) {
        EmployeePojo pojo = new EmployeePojo();
        pojo.employeeId = employee.employeeId;
        pojo.name = employee.name;
        pojo.mobile = employee.mobile;
        pojo.email = employee.email;
        pojo.gender = employee.gender;
        pojo.portraitUrl = employee.portraitUrl;
        pojo.createDt = employee.createDt;
        pojo.updateDt = employee.updateDt;
        pojo.executive = false;
        pojo.organizationId = employee.organizationId;

        EmploymentEntity chosen = chooseEmployment(employments, departments, scope, preferredCompanyId);
        if (chosen == null) {
            return pojo;
        }
        pojo.companyId = chosen.companyId;
        pojo.title = chosen.title;
        pojo.level = chosen.level;
        pojo.jobNumber = chosen.jobNumber;
        pojo.joinTime = chosen.joinTime;
        pojo.type = chosen.type;
        pojo.office = chosen.office;
        pojo.ext = chosen.ext;
        pojo.city = chosen.city;
        Set<String> executiveIds = executiveIdsByCompany.get(chosen.companyId);
        pojo.executive = executiveIds != null && executiveIds.contains(employee.employeeId);

        EmploymentDeptEntity primary = null;
        EmploymentDeptEntity first = null;
        for (EmploymentDeptEntity dept : departments) {
            if (dept.companyId != chosen.companyId) {
                continue;
            }
            if (first == null) {
                first = dept;
            }
            if (dept.isPrimary) {
                primary = dept;
                break;
            }
        }
        EmploymentDeptEntity display = primary != null ? primary : first;
        if (display != null) {
            pojo.primaryDepartmentId = display.departmentId;
            pojo.organizationId = display.departmentId;
            pojo.sort = display.sort;
        }
        return pojo;
    }

    private EmploymentEntity chooseEmployment(List<EmploymentEntity> employments,
                                              List<EmploymentDeptEntity> departments,
                                              ReadScope scope,
                                              Integer preferredCompanyId) {
        if (employments == null || employments.isEmpty()) {
            return null;
        }
        if (preferredCompanyId != null && preferredCompanyId > 0) {
            for (EmploymentEntity employment : employments) {
                if (employment.companyId == preferredCompanyId) {
                    return employment;
                }
            }
        }
        for (EmploymentEntity employment : employments) {
            if (companyReadable(employment.companyId, departments, scope)) {
                return employment;
            }
        }
        return employments.get(0);
    }

    private boolean companyReadable(int companyId, List<EmploymentDeptEntity> departments, ReadScope scope) {
        for (EmploymentDeptEntity dept : departments) {
            if (dept.companyId == companyId && scope.canReadOrgMembers(dept.departmentId)) {
                return true;
            }
        }
        return scope.isAll();
    }

    private Map<String, List<EmploymentEntity>> groupEmployments(List<EmploymentEntity> list) {
        Map<String, List<EmploymentEntity>> map = new HashMap<>();
        for (EmploymentEntity entity : list) {
            map.computeIfAbsent(entity.employeeId, k -> new ArrayList<>()).add(entity);
        }
        return map;
    }
}
