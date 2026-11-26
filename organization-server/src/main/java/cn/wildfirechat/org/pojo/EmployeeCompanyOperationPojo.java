package cn.wildfirechat.org.pojo;

/** 员工 × 公司/部门的操作请求：移出部门、本公司离职、跨公司调动共用 */
public class EmployeeCompanyOperationPojo {
    public String employeeId;
    public int companyId;
    public int departmentId;
    public int fromCompanyId;
    public int toCompanyId;
    public int toDepartmentId;
    /** 跨公司调动时带入新公司的任职信息（职位/工号/入职时间等），可为空 */
    public EmployeePojo employment;
}
