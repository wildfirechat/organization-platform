package cn.wildfirechat.org.importer;

/** 导入预检错误：行号 / 字段 / 原因 */
public class ImportError {
    public int rowNo;
    public String column;
    public String reason;

    public ImportError() {
    }

    public ImportError(int rowNo, String column, String reason) {
        this.rowNo = rowNo;
        this.column = column;
        this.reason = reason;
    }
}
