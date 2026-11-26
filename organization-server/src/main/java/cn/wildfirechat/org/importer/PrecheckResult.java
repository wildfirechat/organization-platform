package cn.wildfirechat.org.importer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 整文件预检结果：全部错误 + 可执行的组织/人员计划 */
public class PrecheckResult {

    /** 默认最多保存的错误明细条数，可通过 organization.import.max-error-details 配置 */
    public static final int DEFAULT_MAX_ERROR_DETAILS = 2000;

    /** 实际保存的错误明细（最多 maxErrorDetails 条） */
    public final List<ImportError> errors = new ArrayList<>();
    public final List<ImportRow> rows = new ArrayList<>();
    /** 组织计划：完整路径 -> 计划 */
    public final Map<String, OrgPlan> organizations = new LinkedHashMap<>();
    /** 部门领导：叶子路径 -> 行号 */
    public final Map<String, Integer> managerByPath = new LinkedHashMap<>();
    /** 总数据行数（不含空行） */
    public int totalRows;
    /** 预检错误总条数（不受明细上限影响，可能大于 errors.size()） */
    public int totalErrorCount;
    /** 是否因为超过明细上限而截断 */
    public boolean truncated;
    /** 本次允许保存的最大错误明细条数 */
    public final int maxErrorDetails;

    public PrecheckResult() {
        this(DEFAULT_MAX_ERROR_DETAILS);
    }

    public PrecheckResult(int maxErrorDetails) {
        this.maxErrorDetails = maxErrorDetails > 0 ? maxErrorDetails : DEFAULT_MAX_ERROR_DETAILS;
    }

    public boolean hasErrors() {
        return totalErrorCount > 0;
    }

    public void addError(int rowNo, String column, String reason) {
        totalErrorCount++;
        if (errors.size() >= maxErrorDetails) {
            truncated = true;
            return;
        }
        errors.add(new ImportError(rowNo, column, reason));
    }

    /** 组织创建计划 */
    public static class OrgPlan {
        public String path;
        public String parentPath;
        public String name;
        public int depth;
        /** 已存在的组织 ID，0 表示需要新建 */
        public int existingId;
        /** 执行阶段回填的新建 ID */
        public int createdId;
        /** 所属公司 ID（根节点为自己） */
        public int companyId;
        public boolean existingRoot;
    }
}
