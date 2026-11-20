package cn.wildfirechat.org.pojo;

public class OrganizationPojo {
    public int id;
    public int parentId;
    public String managerId;
    public String name;
    public String description;
    public String portraitUrl;
    public String tel;
    public String office;
    public String groupId;
    public int memberCount;
    public int sort;
    public long updateDt;
    public long createDt;
    public boolean hasChildren;
    /** 所属公司（根节点为自己） */
    public int companyId;
    /** 0 公司 / 1 部门 */
    public int orgType;
    /** 0 正常 / 1 停用 */
    public int status;
    /** 仅导航节点：只返回基础字段，人员/领导/人数/群信息不返回 */
    public boolean navOnly;
}
