package cn.wildfirechat.org.importer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 整文件预检结果：全部错误 + 可执行的组织/人员计划 */
public class PrecheckResult {

    /** 预检最多收集的错误条数，避免超大文件把响应和库打爆 */
    public static final int MAX_ERRORS = 2000;

    public final List<ImportError> errors = new ArrayList<>();
    public final List<ImportRow> rows = new ArrayList<>();
    /** 组织计划：完整路径 -> 计划 */
    public final Map<String, OrgPlan> organizations = new LinkedHashMap<>();
    /** 部门领导：叶子路径 -> 行号 */
    public final Map<String, Integer> managerByPath = new LinkedHashMap<>();
    /** 总数据行数（不含空行） */
    public int totalRows;
    public boolean truncated;

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public void addError(int rowNo, String column, String reason) {
        if (errors.size() >= MAX_ERRORS) {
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
