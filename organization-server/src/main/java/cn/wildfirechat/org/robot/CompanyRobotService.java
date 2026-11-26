package cn.wildfirechat.org.robot;

import cn.wildfirechat.org.RestResult;
import cn.wildfirechat.org.config.SystemConfigService;
import cn.wildfirechat.org.jpa.CompanyRobotEntity;
import cn.wildfirechat.org.jpa.CompanyRobotRepository;
import cn.wildfirechat.org.pojo.CompanyRobotPojo;
import cn.wildfirechat.org.pojo.CompanyRobotRequest;
import cn.wildfirechat.org.pojo.PageResponse;
import cn.wildfirechat.org.scope.ClientVisibility;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import cn.wildfirechat.pojos.InputOutputUserInfo;
import cn.wildfirechat.sdk.UserAdmin;
import cn.wildfirechat.sdk.model.IMResult;
import cn.wildfirechat.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 公司机器人列表：每个公司独立维护自己的机器人，支持排序；客户端接口返回排序后的列表。
 */
@Service
public class CompanyRobotService {

    private static final Logger LOG = LoggerFactory.getLogger(CompanyRobotService.class);

    /** IM 用户类型：0-普通用户，1-机器人，2-设备 */
    private static final int IM_USER_TYPE_ROBOT = 1;

    @Autowired
    private CompanyRobotRepository companyRobotRepository;
    @Autowired
    private ScopeService scopeService;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;
    @Autowired
    private SystemConfigService systemConfigService;

    // ------------------------------------------------------------------ 管理后台

    public RestResult listForAdmin(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        ScopeContext scope = scopeService.requireAdminScope();
        if (!scope.canViewCompany(companyId)) {
            return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
        }
        int page = request == null || request.page < 0 ? 0 : request.page;
        int count = request == null || request.count <= 0 ? 20 : Math.min(request.count, 200);
        Page<CompanyRobotEntity> entityPage = companyRobotRepository.findByCompanyId(companyId,
                PageRequest.of(page, count, Sort.by(Sort.Direction.ASC, "sort")));
        PageResponse<CompanyRobotPojo> response = new PageResponse<>();
        response.currentPage = page;
        response.totalCount = (int) entityPage.getTotalElements();
        response.totalPages = entityPage.getTotalPages();
        response.contents = toPojos(entityPage.getContent());
        return RestResult.ok(response);
    }

    /** 全量有序机器人ID，管理端拖拽排序时用于拼出完整顺序 */
    public RestResult listIds(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        ScopeContext scope = scopeService.requireAdminScope();
        if (!scope.canViewCompany(companyId)) {
            return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
        }
        List<String> ids = new ArrayList<>();
        for (CompanyRobotEntity entity : companyRobotRepository.findByCompanyIdOrderBySortAsc(companyId)) {
            ids.add(entity.robotId);
        }
        return RestResult.ok(ids);
    }

    @Transactional
    public RestResult add(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        String robotId = request == null || request.robotId == null ? "" : request.robotId.trim();
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        if (robotId.isEmpty()) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code, "请输入机器人ID", null);
        }
        checkManageCompany(companyId);
        if (companyRobotRepository.findByCompanyIdAndRobotId(companyId, robotId).isPresent()) {
            return RestResult.result(RestResult.RestCode.ERROR_ALREADY_EXIST.code, "机器人 " + robotId + " 已在该公司列表中", null);
        }

        InputOutputUserInfo robot;
        try {
            IMResult<InputOutputUserInfo> result = UserAdmin.getUserByUserId(robotId);
            if (result == null || result.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS || result.getResult() == null) {
                return RestResult.result(RestResult.RestCode.ERROR_NOT_EXIST.code,
                        "没有找到机器人 " + robotId, null);
            }
            robot = result.getResult();
            if (robot.getType() != IM_USER_TYPE_ROBOT) {
                return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code,
                        robotId + " 不是机器人用户", null);
            }
        } catch (Exception e) {
            LOG.error("query robot from IM failed, robotId: {}, error: {}", robotId, e.getMessage(), e);
            return RestResult.result(RestResult.RestCode.ERROR_SERVER_ERROR.code,
                    "查询机器人失败，请稍后重试", null);
        }

        long now = System.currentTimeMillis();
        CompanyRobotEntity entity = new CompanyRobotEntity();
        entity.companyId = companyId;
        entity.robotId = robotId;
        entity.robotName = !isEmpty(robot.getDisplayName()) ? robot.getDisplayName()
                : (!isEmpty(robot.getName()) ? robot.getName() : robotId);
        entity.portraitUrl = robot.getPortrait();
        entity.sort = companyRobotRepository.maxSort(companyId) + 1;
        entity.createdAt = now;
        companyRobotRepository.save(entity);
        systemConfigService.bumpOrgVersion();
        LOG.info("company robot added, companyId: {}, robotId: {}", companyId, robotId);
        return RestResult.ok(toPojo(entity));
    }

    @Transactional
    public RestResult delete(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        String robotId = request == null || request.robotId == null ? "" : request.robotId.trim();
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        if (robotId.isEmpty()) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code, "机器人ID不能为空", null);
        }
        checkManageCompany(companyId);
        companyRobotRepository.findByCompanyIdAndRobotId(companyId, robotId).ifPresent(companyRobotRepository::delete);
        normalizeSort(companyId);
        systemConfigService.bumpOrgVersion();
        LOG.info("company robot removed, companyId: {}, robotId: {}", companyId, robotId);
        return RestResult.ok(null);
    }

    /** 按前端拖拽后的顺序重排 */
    @Transactional
    public RestResult sort(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        List<String> robotIds = request.robotIds;
        if (robotIds == null || robotIds.isEmpty()) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code, "机器人顺序不能为空", null);
        }
        checkManageCompany(companyId);
        List<CompanyRobotEntity> existing = companyRobotRepository.findByCompanyIdOrderBySortAsc(companyId);
        Map<String, CompanyRobotEntity> byId = new HashMap<>();
        for (CompanyRobotEntity entity : existing) {
            byId.put(entity.robotId, entity);
        }
        Set<String> ordered = new LinkedHashSet<>(robotIds);
        if (ordered.size() != robotIds.size() || ordered.size() != existing.size()
                || !byId.keySet().containsAll(ordered)) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code,
                    "机器人列表已变化，请刷新后重试", null);
        }
        int sort = 1;
        List<CompanyRobotEntity> toSave = new ArrayList<>();
        for (String robotId : ordered) {
            CompanyRobotEntity entity = byId.get(robotId);
            if (entity != null) {
                entity.sort = sort++;
                toSave.add(entity);
            }
        }
        companyRobotRepository.saveAll(toSave);
        systemConfigService.bumpOrgVersion();
        return RestResult.ok(toPojos(toSave));
    }

    // ------------------------------------------------------------------ 客户端

    public RestResult listForClient(CompanyRobotRequest request) {
        int companyId = request == null ? 0 : request.companyId;
        RestResult invalid = checkCompany(companyId);
        if (invalid != null) {
            return invalid;
        }
        ScopeService.PrincipalType type = scopeService.principalType();
        if (type == ScopeService.PrincipalType.CLIENT) {
            ClientVisibility visibility = scopeService.clientVisibility(scopeService.currentAccount());
            if (!visibility.canViewCompany(companyId)) {
                return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
            }
        } else if (type == ScopeService.PrincipalType.ADMIN) {
            ScopeContext scope = scopeService.requireAdminScope();
            if (!scope.canViewCompany(companyId)) {
                return RestResult.error(RestResult.RestCode.ERROR_NO_RIGHT);
            }
        } else {
            return RestResult.error(RestResult.RestCode.ERROR_NOT_LOGIN);
        }
        return RestResult.ok(toPojos(companyRobotRepository.findByCompanyIdOrderBySortAsc(companyId)));
    }

    // ------------------------------------------------------------------ helpers

    private RestResult checkCompany(int companyId) {
        if (companyId <= 0) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code, "请选择公司", null);
        }
        if (!organizationTreeCache.isCompany(companyId)) {
            return RestResult.result(RestResult.RestCode.ERROR_INVALID_PARAMETER.code, "公司不存在", null);
        }
        return null;
    }

    private void checkManageCompany(int companyId) {
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageCompany(companyId)) {
            throw new cn.wildfirechat.org.exception.ScopeDeniedException("manage company denied: " + companyId);
        }
    }

    private void normalizeSort(int companyId) {
        List<CompanyRobotEntity> list = companyRobotRepository.findByCompanyIdOrderBySortAsc(companyId);
        int sort = 1;
        for (CompanyRobotEntity entity : list) {
            entity.sort = sort++;
        }
        companyRobotRepository.saveAll(list);
    }

    private List<CompanyRobotPojo> toPojos(List<CompanyRobotEntity> entities) {
        List<CompanyRobotPojo> result = new ArrayList<>();
        for (CompanyRobotEntity entity : entities) {
            result.add(toPojo(entity));
        }
        return result;
    }

    private CompanyRobotPojo toPojo(CompanyRobotEntity entity) {
        CompanyRobotPojo pojo = new CompanyRobotPojo();
        pojo.companyId = entity.companyId;
        pojo.robotId = entity.robotId;
        pojo.robotName = entity.robotName;
        pojo.portraitUrl = entity.portraitUrl;
        pojo.sort = entity.sort;
        pojo.createdAt = entity.createdAt;
        return pojo;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.trim().isEmpty();
    }
}
