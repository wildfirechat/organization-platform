package cn.wildfirechat.org.importer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 预检错误计数/明细上限测试：总错误数必须准确，明细按上限截断。 */
class PrecheckResultTests {

    @Test
    void totalErrorCountIsAccurateWhenDetailsAreCapped() {
        PrecheckResult result = new PrecheckResult(2);
        for (int i = 0; i < 5; i++) {
            result.addError(i + 3, "手机号", "第" + i + "条错误");
        }
        assertEquals(5, result.totalErrorCount);
        assertEquals(2, result.errors.size());
        assertTrue(result.truncated);
        assertTrue(result.hasErrors());
    }

    @Test
    void detailsAreNotTruncatedUnderLimit() {
        PrecheckResult result = new PrecheckResult(10);
        result.addError(3, "姓名", "姓名不能为空");
        assertEquals(1, result.totalErrorCount);
        assertEquals(1, result.errors.size());
        assertFalse(result.truncated);
    }

    @Test
    void headerErrorAbortsBeforeParsingRows() {
        // 该断言在 ImportPrecheck 中通过“表头错误直接返回”实现，这里只验证计数模型；
        // 实际表头提前返回见 ImportPrecheckH2Tests.wrongHeaderIsRejected
        PrecheckResult result = new PrecheckResult(2000);
        result.addError(2, "表头", "表头不正确");
        assertTrue(result.hasErrors());
        assertEquals(0, result.totalRows);
    }
}
