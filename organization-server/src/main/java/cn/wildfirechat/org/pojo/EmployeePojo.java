package cn.wildfirechat.org.pojo;

public class EmployeePojo {
    public String employeeId;
    /** 主部门 ID（与 t_employee.organization_id 兼容，来源为主部门任职） */
    public int organizationId;
    /** 当前展示的任职所属公司 */
    public int companyId;
    /** 主部门 ID（显式字段，语义同 organizationId） */
    public int primaryDepartmentId;
    public String name;
    public String title;
    public int level;
    public String mobile;
    public String password;
    public String email;
    public String ext;
    public String office;
    public String city;
    public String portraitUrl;
    public String jobNumber;
    public String joinTime;
    public int type;
    public int gender;
    public int sort;
    public long createDt;
    public long updateDt;
    /** 是否高管（来自 t_executive，读取员工时关联带上） */
    public boolean executive;
    /** 全局个人资料是否可编辑：跨公司人员对普通管理员只读 */
    public boolean globalProfileEditable;
}
