package com.didiglobal.turbo.engine.util.impl;

import com.didiglobal.turbo.engine.common.ErrorEnum;
import com.didiglobal.turbo.engine.exception.ProcessException;
import com.didiglobal.turbo.engine.util.ExpressionCalculator;
import com.didiglobal.turbo.engine.util.GroovyUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

public class GroovyExpressionCalculator implements ExpressionCalculator {

    private static final Logger LOGGER = LoggerFactory.getLogger(GroovyExpressionCalculator.class);

    @Override
    public Boolean calculate(String expression, Map<String, Object> dataMap) throws ProcessException {
        if (expression.startsWith("${") && expression.endsWith("}")) {
            expression = expression.substring(2, expression.length() - 1);
        }
        Object result;
        try {
            result = GroovyUtil.execute(expression, dataMap);
        } catch (Exception e) {
            // 编译异常可能包含脚本正文，拒绝的变量也不能再通过日志序列化访问。
            LOGGER.warn("Groovy route calculation failed.||errorType={}", e.getClass().getSimpleName());
            throw new ProcessException(ErrorEnum.GROOVY_CALCULATE_FAILED);
        }
        if (!(result instanceof Boolean)) {
            throw new ProcessException(ErrorEnum.GROOVY_CALCULATE_FAILED, "expression is not instanceof bool.");
        }
        return (Boolean) result;
    }
}
