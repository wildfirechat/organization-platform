package cn.wildfirechat.org.exception;

/**
 * 数据范围校验失败（越权访问）。由全局异常处理转换为“没有权限”，不暴露具体范围信息。
 */
public class ScopeDeniedException extends RuntimeException {

    public ScopeDeniedException(String message) {
        super(message);
    }
}
