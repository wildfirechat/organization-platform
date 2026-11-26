package cn.wildfirechat.org.jpa;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.IdClass;
import javax.persistence.Table;
import java.io.Serializable;

/**
 * 公司机器人列表。每个公司独立维护，一个机器人可以出现在多个公司的列表里。
 * sort 用于客户端/管理后台展示时排序（从小到大）。
 */
@Entity
@Table(name = "t_company_robot")
@IdClass(CompanyRobotId.class)
public class CompanyRobotEntity implements Serializable {

    @Id
    @Column(name = "company_id")
    public int companyId;

    @Id
    @Column(name = "robot_id", length = 64)
    public String robotId;

    /** 添加时的机器人名称快照（IM 里可能改名，列表仍显示快照） */
    @Column(name = "robot_name", length = 128)
    public String robotName;

    @Column(name = "portrait_url", length = 1024)
    public String portraitUrl;

    @Column(name = "sort")
    public int sort;

    @Column(name = "created_at")
    public long createdAt;
}
