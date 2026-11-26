package cn.wildfirechat.org.importer;

import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.tree.OrganizationTreeCache;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.FileInputStream;
import java.util.*;

/**
 * Excel 导入整文件预检。
 *
 * <p>与旧实现“遇到第一条错误就返回”不同：这里读取整个文件，汇总全部错误（行号/字段/原因），
 * 只有零错误才允许进入正式导入。校验覆盖：
 * <ul>
 *   <li>文件与模板：能否解析、表头是否正确、必填列；</li>
 *   <li>字段：必填、手机号/邮箱格式、性别/人员类型/级别/入职时间、字段长度、密码强度；</li>
 *   <li>文件内部一致性：手机号/用户ID/邮箱重复、资料冲突、部门路径重复、领导标记冲突；</li>
 *   <li>数据库一致性：人员匹配（用户ID/手机号/邮箱指向同一人）、已有人员资料是否一致、密码不可覆盖、工号唯一性；</li>
 *   <li>管理范围：根公司是否允许新建、路径中已有组织是否可见、新增节点父级是否可管理、叶子部门是否可管理。</li>
 * </ul>
 */
@Component
public class ImportPrecheck {

    private static final Logger LOG = LoggerFactory.getLogger(ImportPrecheck.class);

    private static final int COLUMN_COUNT = 16;
    private static final int MAX_LENGTH_NAME = 64;
    private static final int MAX_LENGTH_MOBILE = 64;
    private static final int MAX_LENGTH_EMAIL = 64;
    private static final int MAX_LENGTH_JOB_NUMBER = 64;
    private static final int MAX_LENGTH_JOIN_TIME = 16;
    private static final int MAX_LENGTH_TITLE = 512;
    private static final int MAX_LENGTH_OFFICE = 1024;
    private static final int MAX_LENGTH_EXT = 64;
    private static final int MAX_LENGTH_CITY = 64;

    private static final Set<String> ALLOWED_TYPES = new HashSet<>(Arrays.asList("", "正式", "实习", "外包", "劳务", "顾问"));
    private static final Set<String> ALLOWED_GENDERS = new HashSet<>(Arrays.asList("", "男", "女"));
    private static final Set<String> ALLOWED_MANAGER_FLAGS = new HashSet<>(Arrays.asList("", "是", "否"));

    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;
    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;
    @Autowired
    private EmploymentRepository employmentRepository;
    @Autowired
    private OrganizationTreeCache organizationTreeCache;

    /** 一次查询 IN 的元素个数，避免 10W 行导入时 SQL 占位符过多/超长 */
    private static final int QUERY_BATCH_SIZE = 1000;

    /** 导入预检最多保存的错误明细条数（总错误数仍会完整统计） */
    @Value("${organization.import.max-error-details:2000}")
    private int maxErrorDetails = PrecheckResult.DEFAULT_MAX_ERROR_DETAILS;

    public PrecheckResult validate(File file, ScopeContext scope) {
        PrecheckResult result = new PrecheckResult(maxErrorDetails);
        Map<String, OrganizationEntity> existingOrganizations = buildExistingOrganizationPaths();
        Map<String, Integer> existingRootIdByCompanyName = new HashMap<>();
        for (OrganizationEntity entity : organizationTreeCache.all()) {
            if (entity.parentId == 0) {
                existingRootIdByCompanyName.put(entity.name, entity.id);
            }
        }

        Set<String> fileMobiles = new HashSet<>();
        Set<String> fileUserIds = new HashSet<>();
        Set<String> fileEmails = new HashSet<>();
        Map<String, Integer> jobNumberInFile = new HashMap<>();
        Map<String, Integer> mobileRow = new HashMap<>();

        try (FileInputStream fis = new FileInputStream(file);
             XSSFWorkbook workbook = new XSSFWorkbook(fis)) {
            if (workbook.getNumberOfSheets() == 0) {
                result.addError(0, "文件", "Excel 中没有可读取的工作表");
                return result;
            }
            Iterator<Row> iterator = workbook.getSheetAt(0).rowIterator();
            int rowIndex = 0;
            while (iterator.hasNext()) {
                Row row = iterator.next();
                rowIndex++;
                if (rowIndex == 1) {
                    // 说明行
                    continue;
                }
                if (rowIndex == 2) {
                    if (!validateHeader(row, result)) {
                        // 表头/模板错误时继续逐行校验没有意义，直接结束，避免产生海量重复错误
                        return result;
                    }
                    continue;
                }
                ImportRow data = parseRow(row, rowIndex, result);
                if (data == null) {
                    continue;
                }
                result.totalRows++;
                result.rows.add(data);

                // ---- 文件内部一致性
                if (!fileMobiles.add(data.mobile)) {
                    result.addError(rowIndex, "手机号", "文件内手机号重复：" + data.mobile);
                } else {
                    mobileRow.put(data.mobile, rowIndex);
                }
                if (!isBlank(data.userId) && !fileUserIds.add(data.userId)) {
                    result.addError(rowIndex, "用户ID", "文件内用户ID重复：" + data.userId);
                }
                if (!isBlank(data.email) && !fileEmails.add(data.email)) {
                    result.addError(rowIndex, "邮箱", "文件内邮箱重复：" + data.email);
                }
                if (!isBlank(data.jobNumber)) {
                    Set<String> companies = companiesOfPaths(data.leafPaths);
                    for (String company : companies) {
                        String key = company + "|" + data.jobNumber;
                        Integer previous = jobNumberInFile.put(key, rowIndex);
                        if (previous != null) {
                            result.addError(rowIndex, "工号", "文件内同一公司工号重复：" + data.jobNumber);
                        }
                    }
                }

                // ---- 管理范围 + 组织解析
                for (String path : data.leafPaths) {
                    resolvePath(path, rowIndex, result, scope, existingOrganizations);
                }
                for (String managerPath : data.managerPaths) {
                    Integer previous = result.managerByPath.put(managerPath, rowIndex);
                    if (previous != null) {
                        result.addError(rowIndex, "部门负责人", "部门「" + managerPath + "」在文件内被指定了多个负责人");
                    }
                }
            }
        } catch (Exception e) {
            LOG.error("import precheck failed to parse file: {}", e.getMessage(), e);
            result.addError(0, "文件", "文件无法解析，请确认使用最新模板且为 .xlsx 文件：" + e.getMessage());
            return result;
        }

        if (result.totalRows == 0) {
            result.addError(0, "文件", "文件中没有可导入的数据行");
            return result;
        }
        if (result.rows.size() < result.totalRows) {
            // 有非法行被跳过但错误已记录；仍继续做数据库校验以便一次性汇总
            LOG.info("import precheck: {} rows, {} errors so far", result.totalRows, result.errors.size());
        }

        matchExistingEmployees(result);
        validateJobNumbersInDatabase(result, existingRootIdByCompanyName);
        return result;
    }

    // ------------------------------------------------------------------ 解析与字段校验

    private boolean validateHeader(Row row, PrecheckResult result) {
        if (row == null) {
            result.addError(2, "表头", "缺少表头行，请使用最新模板");
            return false;
        }
        List<String> headers = new ArrayList<>();
        for (int i = 0; i < COLUMN_COUNT; i++) {
            headers.add(cellString(row.getCell(i)));
        }
        if (!headers.get(0).contains("用户") || !headers.get(1).contains("姓名")
                || !headers.get(2).contains("手机") || !headers.get(4).contains("部门")) {
            result.addError(2, "表头", "表头不正确，请下载并使用最新导入模板（不要增删列）");
            return false;
        }
        return true;
    }

    private ImportRow parseRow(Row row, int rowNo, PrecheckResult result) {
        ImportRow data = new ImportRow();
        data.rowNo = rowNo;
        int index = 0;
        data.userId = cellString(row.getCell(index++));
        data.name = cellString(row.getCell(index++));
        data.mobile = cellString(row.getCell(index++));
        data.email = cellString(row.getCell(index++));
        data.department = cellString(row.getCell(index++)).replace("，", ",").trim();
        data.jobNumber = cellString(row.getCell(index++));
        data.gender = cellString(row.getCell(index++));
        data.city = cellString(row.getCell(index++));
        data.type = cellString(row.getCell(index++));
        data.manager = cellString(row.getCell(index++)).replace("，", ",").trim();
        data.office = cellString(row.getCell(index++));
        data.ext = cellString(row.getCell(index++));
        data.joinTime = cellString(row.getCell(index++));
        data.title = cellString(row.getCell(index++));
        data.level = cellString(row.getCell(index++));
        data.password = cellString(row.getCell(index));

        if (isBlank(data.mobile) && isBlank(data.name) && isBlank(data.department)) {
            return null; // 空行
        }
        boolean valid = true;
        if (isBlank(data.name)) {
            result.addError(rowNo, "姓名", "姓名不能为空");
            valid = false;
        }
        if (isBlank(data.mobile)) {
            result.addError(rowNo, "手机号", "手机号不能为空");
            valid = false;
        } else if (!data.mobile.matches("^[0-9]{6,20}$")) {
            result.addError(rowNo, "手机号", "手机号格式不正确：" + data.mobile);
            valid = false;
        }
        if (!isBlank(data.email) && !data.email.matches("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")) {
            result.addError(rowNo, "邮箱", "邮箱格式不正确：" + data.email);
            valid = false;
        }
        if (isBlank(data.department)) {
            result.addError(rowNo, "部门", "部门路径不能为空");
            valid = false;
        }
        if (!ALLOWED_GENDERS.contains(data.gender)) {
            result.addError(rowNo, "性别", "性别只能填 男 / 女 / 空");
            valid = false;
        }
        if (!ALLOWED_TYPES.contains(data.type)) {
            result.addError(rowNo, "人员类型", "人员类型只能填 正式/实习/外包/劳务/顾问 或留空");
            valid = false;
        }
        if (!isBlank(data.level)) {
            try {
                int level = Integer.parseInt(data.level);
                if (level < 0 || level > 999) {
                    result.addError(rowNo, "级别", "级别需要是 0-999 的整数");
                    valid = false;
                }
            } catch (NumberFormatException e) {
                result.addError(rowNo, "级别", "级别需要是整数：" + data.level);
                valid = false;
            }
        }
        if (!isBlank(data.joinTime) && !data.joinTime.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            result.addError(rowNo, "入职时间", "入职时间格式应为 YYYY-MM-DD：" + data.joinTime);
            valid = false;
        }
        if (!isBlank(data.password) && data.password.length() < 6) {
            result.addError(rowNo, "登录密码", "登录密码至少 6 位");
            valid = false;
        }
        valid &= checkLength(result, rowNo, "姓名", data.name, MAX_LENGTH_NAME);
        valid &= checkLength(result, rowNo, "用户ID", data.userId, MAX_LENGTH_MOBILE);
        valid &= checkLength(result, rowNo, "手机号", data.mobile, MAX_LENGTH_MOBILE);
        valid &= checkLength(result, rowNo, "邮箱", data.email, MAX_LENGTH_EMAIL);
        valid &= checkLength(result, rowNo, "工号", data.jobNumber, MAX_LENGTH_JOB_NUMBER);
        valid &= checkLength(result, rowNo, "入职时间", data.joinTime, MAX_LENGTH_JOIN_TIME);
        valid &= checkLength(result, rowNo, "职务", data.title, MAX_LENGTH_TITLE);
        valid &= checkLength(result, rowNo, "工位", data.office, MAX_LENGTH_OFFICE);
        valid &= checkLength(result, rowNo, "分机号", data.ext, MAX_LENGTH_EXT);
        valid &= checkLength(result, rowNo, "城市", data.city, MAX_LENGTH_CITY);

        // 多部门路径 + 负责人标记
        String[] paths = data.department.split(",");
        String[] managers = data.manager.split(",");
        for (String path : paths) {
            String trimmed = path.trim();
            if (trimmed.isEmpty()) {
                result.addError(rowNo, "部门", "部门路径中存在空路径");
                valid = false;
                continue;
            }
            if (trimmed.contains("//") || trimmed.startsWith("/") || trimmed.endsWith("/")) {
                result.addError(rowNo, "部门", "部门路径层级不完整：" + trimmed);
                valid = false;
                continue;
            }
            if (data.leafPaths.contains(trimmed)) {
                result.addError(rowNo, "部门", "同一部门路径重复：" + trimmed);
                valid = false;
                continue;
            }
            data.leafPaths.add(trimmed);
        }
        if (managers.length == 1 && isBlank(managers[0])) {
            // 未填负责人：默认全部否
        } else if (managers.length != paths.length) {
            result.addError(rowNo, "部门负责人", "部门数量与负责人标记数量不一致，多部门时请用英文逗号一一对应");
            valid = false;
        } else {
            for (int i = 0; i < managers.length; i++) {
                String flag = managers[i].trim();
                if (!ALLOWED_MANAGER_FLAGS.contains(flag)) {
                    result.addError(rowNo, "部门负责人", "部门负责人只能填 是 / 否 / 空");
                    valid = false;
                    continue;
                }
                if ("是".equals(flag)) {
                    data.managerPaths.add(paths[i].trim());
                }
            }
        }
        return valid ? data : data;
    }

    private boolean checkLength(PrecheckResult result, int rowNo, String column, String value, int max) {
        if (value != null && value.length() > max) {
            result.addError(rowNo, column, column + " 长度不能超过 " + max + " 个字符");
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 组织路径与管理范围

    /**
     * 解析一条部门路径：已有的层级只要求可见（祖先仅导航），新增层级要求父级可管理，叶子必须可管理。
     */
    private void resolvePath(String path, int rowNo, PrecheckResult result, ScopeContext scope,
                             Map<String, OrganizationEntity> existingOrganizations) {
        String[] segments = path.split("/");
        String currentPath = "";
        boolean parentManageable = scope.isPlatformAdmin();
        Integer lastExistingId = null;
        for (int i = 0; i < segments.length; i++) {
            String name = segments[i].trim();
            currentPath = currentPath.isEmpty() ? name : currentPath + "/" + name;
            OrganizationEntity existing = existingOrganizations.get(currentPath);
            if (existing != null) {
                boolean manageable = scope.isPlatformAdmin() || scope.canManageOrg(existing.id);
                if (!scope.isPlatformAdmin() && !scope.canViewOrg(existing.id)) {
                    result.addError(rowNo, "部门", "组织「" + currentPath + "」不在管理范围内");
                    return;
                }
                parentManageable = manageable;
                lastExistingId = existing.id;
                if (!result.organizations.containsKey(currentPath)) {
                    PrecheckResult.OrgPlan plan = new PrecheckResult.OrgPlan();
                    plan.path = currentPath;
                    plan.parentPath = i == 0 ? null : parentOf(currentPath);
                    plan.name = name;
                    plan.depth = i;
                    plan.existingId = existing.id;
                    plan.existingRoot = i == 0;
                    result.organizations.put(currentPath, plan);
                }
            } else {
                if (i == 0) {
                    if (!scope.isPlatformAdmin()) {
                        result.addError(rowNo, "部门", "普通管理员不能通过导入创建公司「" + name + "」");
                        return;
                    }
                } else if (!parentManageable) {
                    result.addError(rowNo, "部门", "无权在「" + parentOf(currentPath) + "」下创建部门「" + name + "」");
                    return;
                }
                PrecheckResult.OrgPlan plan = new PrecheckResult.OrgPlan();
                plan.path = currentPath;
                plan.parentPath = i == 0 ? null : parentOf(currentPath);
                plan.name = name;
                plan.depth = i;
                plan.existingRoot = i == 0;
                result.organizations.put(currentPath, plan);
                parentManageable = true;
            }
        }
        // 叶子必须可管理：已有部门要 manageable；新建部门天然在范围内
        if (lastExistingId != null && !scope.isPlatformAdmin()
                && !scope.canManageOrg(lastExistingId)) {
            result.addError(rowNo, "部门", "无权把人员导入到「" + path + "」，该部门只是上级导航节点");
        }
    }

    private String parentOf(String path) {
        int index = path.lastIndexOf('/');
        return index < 0 ? null : path.substring(0, index);
    }

    private Set<String> companiesOfPaths(List<String> paths) {
        Set<String> companies = new HashSet<>();
        for (String path : paths) {
            int index = path.indexOf('/');
            companies.add(index < 0 ? path : path.substring(0, index));
        }
        return companies;
    }

    // ------------------------------------------------------------------ 数据库一致性

    private void matchExistingEmployees(PrecheckResult result) {
        Set<String> mobiles = new HashSet<>();
        Set<String> emails = new HashSet<>();
        Set<String> userIds = new HashSet<>();
        for (ImportRow row : result.rows) {
            if (row.mobile != null) {
                mobiles.add(row.mobile);
            }
            if (!isBlank(row.email)) {
                emails.add(row.email);
            }
            if (!isBlank(row.userId)) {
                userIds.add(row.userId);
            }
        }
        Map<String, EmployeeEntity> byMobile = new HashMap<>();
        for (List<String> batch : partition(new ArrayList<>(mobiles))) {
            for (EmployeeEntity employee : employeeEntityRepository.findByMobileIn(batch)) {
                if (employee.mobile != null) {
                    byMobile.put(employee.mobile, employee);
                }
            }
        }
        Map<String, EmployeeEntity> byEmail = new HashMap<>();
        for (List<String> batch : partition(new ArrayList<>(emails))) {
            for (EmployeeEntity employee : employeeEntityRepository.findByEmailIn(batch)) {
                if (employee.email != null) {
                    byEmail.put(employee.email, employee);
                }
            }
        }
        Map<String, EmployeeEntity> byId = new HashMap<>();
        for (List<String> batch : partition(new ArrayList<>(userIds))) {
            for (EmployeeEntity employee : employeeEntityRepository.findAllById(batch)) {
                byId.put(employee.employeeId, employee);
            }
        }

        for (ImportRow row : result.rows) {
            EmployeeEntity matched = null;
            List<EmployeeEntity> candidates = new ArrayList<>();
            if (!isBlank(row.userId) && byId.containsKey(row.userId)) {
                candidates.add(byId.get(row.userId));
            }
            if (byMobile.containsKey(row.mobile)) {
                candidates.add(byMobile.get(row.mobile));
            }
            if (!isBlank(row.email) && byEmail.containsKey(row.email)) {
                candidates.add(byEmail.get(row.email));
            }
            if (candidates.isEmpty()) {
                continue;
            }
            EmployeeEntity first = candidates.get(0);
            boolean conflict = false;
            for (EmployeeEntity candidate : candidates) {
                if (!candidate.employeeId.equals(first.employeeId)) {
                    conflict = true;
                    break;
                }
            }
            if (conflict) {
                result.addError(row.rowNo, "用户ID/手机号/邮箱", "用户ID、手机号、邮箱指向了不同的已有人员，请由超级管理员处理");
                continue;
            }
            matched = first;
            row.existingEmployeeId = matched.employeeId;
            if (!isBlank(row.password)) {
                result.addError(row.rowNo, "登录密码", "已存在人员不能用导入文件中的密码覆盖原有密码");
            }
            if (!equalsText(row.name, matched.name)
                    || !equalsText(row.mobile, matched.mobile)
                    || (!isBlank(row.email) && !equalsText(row.email, matched.email))) {
                result.addError(row.rowNo, "个人资料", "人员已存在（" + matched.employeeId + "）且姓名/手机号/邮箱与现有资料不一致，不能通过导入修改全局个人资料");
            }
        }
    }

    private void validateJobNumbersInDatabase(PrecheckResult result,
                                              Map<String, Integer> existingRootIdByCompanyName) {
        // 按公司分组后批量查，避免 10W 行时逐行 SQL
        Map<Integer, List<ImportRow>> rowsByCompany = new LinkedHashMap<>();
        for (ImportRow row : result.rows) {
            if (isBlank(row.jobNumber) || row.leafPaths.isEmpty()) {
                continue;
            }
            String companyName = row.leafPaths.get(0).split("/")[0];
            Integer companyId = existingRootIdByCompanyName.get(companyName);
            if (companyId == null || companyId <= 0) {
                continue; // 新公司，库内不会有工号冲突
            }
            rowsByCompany.computeIfAbsent(companyId, key -> new ArrayList<>()).add(row);
        }
        for (Map.Entry<Integer, List<ImportRow>> entry : rowsByCompany.entrySet()) {
            int companyId = entry.getKey();
            List<ImportRow> rows = entry.getValue();
            Set<String> jobNumbers = new HashSet<>();
            for (ImportRow row : rows) {
                jobNumbers.add(row.jobNumber);
            }
            Map<String, String> ownerByJobNumber = new HashMap<>();
            for (List<String> batch : partition(new ArrayList<>(jobNumbers))) {
                for (EmploymentEntity employment : employmentRepository
                        .findByCompanyIdAndStatusAndJobNumberIn(companyId, EmploymentEntity.STATUS_ACTIVE, batch)) {
                    ownerByJobNumber.put(employment.jobNumber, employment.employeeId);
                }
            }
            for (ImportRow row : rows) {
                String owner = ownerByJobNumber.get(row.jobNumber);
                if (owner != null && (row.existingEmployeeId == null || !owner.equals(row.existingEmployeeId))) {
                    result.addError(row.rowNo, "工号", "该公司内工号已被占用：" + row.jobNumber);
                }
            }
        }
    }

    private List<List<String>> partition(List<String> values) {
        List<List<String>> result = new ArrayList<>();
        for (int i = 0; i < values.size(); i += QUERY_BATCH_SIZE) {
            result.add(values.subList(i, Math.min(i + QUERY_BATCH_SIZE, values.size())));
        }
        return result;
    }

    private Map<String, OrganizationEntity> buildExistingOrganizationPaths() {
        Map<Integer, OrganizationEntity> byId = new HashMap<>();
        for (OrganizationEntity entity : organizationTreeCache.all()) {
            byId.put(entity.id, entity);
        }
        Map<String, OrganizationEntity> paths = new HashMap<>();
        for (OrganizationEntity entity : byId.values()) {
            paths.put(pathOf(entity, byId), entity);
        }
        return paths;
    }

    private String pathOf(OrganizationEntity entity, Map<Integer, OrganizationEntity> byId) {
        LinkedList<String> names = new LinkedList<>();
        OrganizationEntity current = entity;
        int guard = 0;
        while (current != null && ++guard < 1000) {
            names.addFirst(current.name);
            if (current.parentId <= 0) {
                break;
            }
            current = byId.get(current.parentId);
        }
        return String.join("/", names);
    }

    private static boolean equalsText(String left, String right) {
        String a = left == null ? "" : left.trim();
        String b = right == null ? "" : right.trim();
        return a.equals(b);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String cellString(Cell cell) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            double value = cell.getNumericCellValue();
            if (value == Math.floor(value)) {
                return String.valueOf((long) value);
            }
            return String.valueOf(value);
        }
        if (cell.getCellType() == CellType.BOOLEAN) {
            return String.valueOf(cell.getBooleanCellValue());
        }
        return cell.getStringCellValue() == null ? "" : cell.getStringCellValue().trim();
    }
}
