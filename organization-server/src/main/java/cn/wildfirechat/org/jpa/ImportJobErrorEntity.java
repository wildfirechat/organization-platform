package cn.wildfirechat.org.jpa;

import javax.persistence.*;

/**
 * 导入预检错误明细。整文件预检会汇总全部错误，不能塞在 t_import_job 的 VARCHAR 里，
 * 因此单独建表，按行号/字段/原因存储，支持分页查询与前端按行定位。
 */
@Entity
@Table(name = "t_import_job_error", indexes = {
        @Index(name = "idx_import_job_error_job", columnList = "job_id, row_no")
})
public class ImportJobErrorEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column
    public long id;

    @Column(length = 64, name = "job_id")
    public String jobId;

    /** Excel 行号（从 1 开始，便于用户在 Excel 里定位） */
    @Column(name = "row_no")
    public int rowNo;

    /** MySQL 保留字 COLUMN，不能直接作为列名，映射为 column_name */
    @Column(length = 64, name = "column_name")
    public String columnName;

    @Column(length = 1024)
    public String reason;

    @Column(name = "create_dt")
    public long createDt;
}
