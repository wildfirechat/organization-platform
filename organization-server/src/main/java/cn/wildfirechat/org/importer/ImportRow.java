package cn.wildfirechat.org.importer;

import java.util.ArrayList;
import java.util.List;

/** 一行导入数据（已解析、已做基础校验） */
public class ImportRow {
    public int rowNo;
    public String userId;
    public String name;
    public String mobile;
    public String email;
    public String department;
    public String jobNumber;
    public String gender;
    public String city;
    public String type;
    public String manager;
    public String office;
    public String ext;
    public String joinTime;
    public String title;
    public String level;
    public String password;

    /** 该行解析出的叶子部门路径（多部门，逗号分隔） */
    public List<String> leafPaths = new ArrayList<>();
    /** 该行中标记为部门领导的路径 */
    public List<String> managerPaths = new ArrayList<>();

    /** 命中已有人员时的 employeeId（关联已有人员） */
    public String existingEmployeeId;
    /** 执行阶段回填：本行员工最终 ID */
    public String resolvedEmployeeId;
    /** 执行阶段回填：本行失败原因 */
    public String executeError;
}
