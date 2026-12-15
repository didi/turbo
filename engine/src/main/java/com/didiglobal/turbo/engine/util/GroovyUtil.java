package com.didiglobal.turbo.engine.util;

import com.didiglobal.turbo.engine.common.ErrorEnum;
import com.didiglobal.turbo.engine.exception.ProcessException;
import com.didiglobal.turbo.engine.util.groovy.GroovySandboxExecutor;
import groovy.lang.MissingPropertyException;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

public class GroovyUtil {

    private GroovyUtil() {
    }

    /**
     * 在沙箱中执行条件，沿用缺失变量的错误码。
     *
     * @param expression 去掉外层占位符的 Groovy 条件
     * @param dataMap    当前流程的变量
     * @return 脚本求值结果，空条件返回 null
     * @throws Exception 缺少变量、违反安全策略或脚本求值失败
     */
    public static Object execute(String expression, Map<String, Object> dataMap) throws Exception {
        if (StringUtils.isBlank(expression)) {
            return null;
        }
        try {
            return GroovySandboxExecutor.execute(expression, dataMap);
        } catch (MissingPropertyException mpe) {
            throw new ProcessException(ErrorEnum.MISSING_DATA.getErrNo(), mpe.getMessage());
        }
    }
}
